package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

// ApprovalItem matches protocol/v2/schema.json#/$defs/ApprovalItem.
type ApprovalItem struct {
	ApprovalID        string  `json:"approvalId"`
	MachineID         string  `json:"machineId"`
	Agent             string  `json:"agent"`
	SessionID         string  `json:"sessionId"`
	TurnID            string  `json:"turnId"`
	ContentVersion    string  `json:"contentVersion"`
	Title             string  `json:"title"`
	CommandPreview    string  `json:"commandPreview,omitempty"`
	Cwd               string  `json:"cwd,omitempty"`
	RiskLevel         string  `json:"riskLevel"`
	Status            string  `json:"status"`
	DecidedByDeviceID *string `json:"decidedByDeviceId"`
	CreatedAtMs       int64   `json:"createdAtMs"`
	ExpiresAtMs       int64   `json:"expiresAtMs"`
	ServerRemainingMs int64   `json:"serverRemainingMs"`
}

// ApprovalDecideRequest matches protocol/v2/schema.json#/$defs/ApprovalDecideRequest.
type ApprovalDecideRequest struct {
	CommandID      string `json:"commandId"`
	Decision       string `json:"decision"` // "approve" | "deny"
	ContentVersion string `json:"contentVersion"`
	TurnID         string `json:"turnId"`
	ExpiresAtMs    int64  `json:"expiresAtMs"`
}

var (
	ErrApprovalNotFound = errors.New("approval not found")
	ErrApprovalExpired  = errors.New("approval has expired")
	ErrApprovalStale    = errors.New("approval contentVersion or turnId mismatch")
)

type AlreadyDecidedError struct {
	WinnerDeviceID string
	Decision       string
}

func (e *AlreadyDecidedError) Error() string {
	return "approval already decided"
}

type ApprovalStore struct {
	mu       sync.Mutex
	path     string
	items    map[string]*ApprovalItem
	waiters  map[string]chan string
	hub      *EventHub
	receipts *ReceiptStore
}

type approvalsFile struct {
	Version   int             `json:"version"`
	Approvals []*ApprovalItem `json:"approvals"`
}

func LoadApprovalStore(dir string, hub *EventHub, receipts *ReceiptStore) (*ApprovalStore, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	as := &ApprovalStore{
		path:     filepath.Join(dir, "approvals.json"),
		items:    map[string]*ApprovalItem{},
		waiters:  map[string]chan string{},
		hub:      hub,
		receipts: receipts,
	}
	raw, err := os.ReadFile(as.path)
	if err != nil {
		if os.IsNotExist(err) {
			return as, nil
		}
		return nil, err
	}
	var af approvalsFile
	if json.Unmarshal(raw, &af) == nil {
		for _, item := range af.Approvals {
			if item != nil && item.ApprovalID != "" {
				as.items[item.ApprovalID] = item
			}
		}
	}
	return as, nil
}

func (as *ApprovalStore) persistLocked() error {
	list := make([]*ApprovalItem, 0, len(as.items))
	for _, it := range as.items {
		list = append(list, it)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].CreatedAtMs < list[j].CreatedAtMs })
	if len(list) > 512 {
		list = list[len(list)-512:]
	}
	b, err := json.Marshal(approvalsFile{Version: 2, Approvals: list})
	if err != nil {
		return err
	}
	return writeFileAtomic(as.path, b, 0600)
}

func newApprovalID() string {
	b := make([]byte, 12)
	_, _ = rand.Read(b)
	return "apr_" + hex.EncodeToString(b)
}

func (as *ApprovalStore) withRemaining(it *ApprovalItem, nowMs int64) ApprovalItem {
	cp := *it
	if cp.Status == "pending" {
		rem := cp.ExpiresAtMs - nowMs
		if rem <= 0 {
			cp.ServerRemainingMs = 0
		} else {
			cp.ServerRemainingMs = rem
		}
	} else {
		cp.ServerRemainingMs = 0
	}
	return cp
}

// Create registers a live approval request bound to (contentVersion, turnId, expiresAtMs)
// and returns a waiter channel that delivers "approve" or "deny" once claimed.
func (as *ApprovalStore) Create(machineID, agent, sessionID, turnID, contentVersion, title, cmdPreview, cwd, riskLevel string, ttl time.Duration) (ApprovalItem, <-chan string, error) {
	if ttl <= 0 {
		ttl = 2 * time.Minute
	}
	if riskLevel != "low" && riskLevel != "medium" && riskLevel != "high" {
		riskLevel = "medium"
	}
	now := time.Now().UnixMilli()
	exp := now + ttl.Milliseconds()
	id := newApprovalID()
	item := &ApprovalItem{
		ApprovalID:        id,
		MachineID:         machineID,
		Agent:             agent,
		SessionID:         sessionID,
		TurnID:            turnID,
		ContentVersion:    contentVersion,
		Title:             brief(title, 240),
		CommandPreview:    clip(cmdPreview, 2048),
		Cwd:               brief(cwd, 512),
		RiskLevel:         riskLevel,
		Status:            "pending",
		DecidedByDeviceID: nil,
		CreatedAtMs:       now,
		ExpiresAtMs:       exp,
		ServerRemainingMs: ttl.Milliseconds(),
	}
	ch := make(chan string, 1)

	as.mu.Lock()
	as.items[id] = item
	as.waiters[id] = ch
	if err := as.persistLocked(); err != nil {
		delete(as.items, id)
		delete(as.waiters, id)
		as.mu.Unlock()
		return ApprovalItem{}, nil, err
	}
	cp := as.withRemaining(item, now)
	as.mu.Unlock()

	as.emit(cp)
	return cp, ch, nil
}

// Decide atomically arbitrates concurrent dual-phone approvals (P0-04).
// Only the first valid phone wins; the second receives *AlreadyDecidedError (HTTP 409).
// Recording an approval marks the receipt accepted/approval_recorded, NEVER executed.
func (as *ApprovalStore) Decide(approvalID, deviceID string, req ApprovalDecideRequest, now time.Time) (ApprovalItem, ReceiptRecord, error) {
	if req.Decision != "approve" && req.Decision != "deny" {
		return ApprovalItem{}, ReceiptRecord{}, errors.New("decision must be approve or deny")
	}
	if len(req.CommandID) < 8 || len(req.CommandID) > 128 {
		return ApprovalItem{}, ReceiptRecord{}, errors.New("commandId must be 8..128 chars")
	}

	as.mu.Lock()
	item, ok := as.items[approvalID]
	if !ok {
		as.mu.Unlock()
		return ApprovalItem{}, ReceiptRecord{}, ErrApprovalNotFound
	}
	nowMs := now.UnixMilli()
	if item.Status == "pending" && nowMs > item.ExpiresAtMs {
		item.Status = "expired"
		_ = as.persistLocked()
		as.mu.Unlock()
		return ApprovalItem{}, ReceiptRecord{}, ErrApprovalExpired
	}
	if item.Status != "pending" {
		winner := ""
		if item.DecidedByDeviceID != nil {
			winner = *item.DecidedByDeviceID
		}
		dec := item.Status
		as.mu.Unlock()
		return ApprovalItem{}, ReceiptRecord{}, &AlreadyDecidedError{WinnerDeviceID: winner, Decision: dec}
	}
	if req.ContentVersion != item.ContentVersion || req.TurnID != item.TurnID || req.ExpiresAtMs != item.ExpiresAtMs {
		as.mu.Unlock()
		return ApprovalItem{}, ReceiptRecord{}, ErrApprovalStale
	}

	// Atomically claim the approval.
	status := "denied"
	if req.Decision == "approve" {
		status = "approved"
	}
	winner := deviceID
	item.Status = status
	item.DecidedByDeviceID = &winner
	if err := as.persistLocked(); err != nil {
		item.Status = "pending"
		item.DecidedByDeviceID = nil
		as.mu.Unlock()
		return ApprovalItem{}, ReceiptRecord{}, err
	}
	waiter := as.waiters[approvalID]
	delete(as.waiters, approvalID)
	cp := as.withRemaining(item, nowMs)
	as.mu.Unlock()

	if waiter != nil {
		select {
		case waiter <- req.Decision:
		default:
		}
	}

	var rec ReceiptRecord
	if as.receipts != nil {
		payloadHash := canonicalPayloadHash(req)
		r, _, err := as.receipts.Reserve(cp.MachineID, deviceID, req.CommandID, cp.Agent, cp.SessionID, req.Decision, payloadHash)
		if err == nil {
			// P0-04: approval_recorded -> state="accepted", NEVER "executed"!
			if upd, err2 := as.receipts.Update(cp.MachineID, deviceID, req.CommandID, "accepted", "approval_recorded", cp.TurnID, cp.ApprovalID, "", ""); err2 == nil {
				rec = upd
			} else {
				rec = r
			}
		}
	}
	as.emit(cp)
	return cp, rec, nil
}

// List returns approvals visible under device ACL (recomputing serverRemainingMs).
func (as *ApprovalStore) List(dev *DeviceRecord, agent, sessionID string) []ApprovalItem {
	as.mu.Lock()
	defer as.mu.Unlock()
	nowMs := time.Now().UnixMilli()
	out := make([]ApprovalItem, 0)
	changed := false
	for _, it := range as.items {
		if it.Status == "pending" && nowMs > it.ExpiresAtMs {
			it.Status = "expired"
			changed = true
		}
		if dev != nil && (!dev.canAccessAgent(it.Agent) || !dev.canAccessSession(it.SessionID)) {
			continue
		}
		if agent != "" && it.Agent != agent {
			continue
		}
		if sessionID != "" && it.SessionID != sessionID {
			continue
		}
		out = append(out, as.withRemaining(it, nowMs))
	}
	if changed {
		_ = as.persistLocked()
	}
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAtMs > out[j].CreatedAtMs })
	return out
}

func (as *ApprovalStore) PendingCount(agent, sessionID string) int {
	as.mu.Lock()
	defer as.mu.Unlock()
	nowMs := time.Now().UnixMilli()
	n := 0
	for _, it := range as.items {
		if it.Status == "pending" && nowMs <= it.ExpiresAtMs && it.Agent == agent && it.SessionID == sessionID {
			n++
		}
	}
	return n
}

func (as *ApprovalStore) emit(item ApprovalItem) {
	if as.hub == nil {
		return
	}
	var payload map[string]any
	b, _ := json.Marshal(item)
	_ = json.Unmarshal(b, &payload)
	go func() {
		as.hub.Publish("summary", item.Agent, item.SessionID, "approval", payload)
		as.hub.Publish("focus", item.Agent, item.SessionID, "approval", payload)
	}()
}
