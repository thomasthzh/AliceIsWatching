package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

const maxPersistedReceipts = 4096

// ReceiptRecord matches protocol/v2/schema.json#/$defs/Receipt.
type ReceiptRecord struct {
	CommandID     string  `json:"commandId"`
	MachineID     string  `json:"machineId"`
	DeviceID      string  `json:"deviceId"`
	Agent         string  `json:"agent"`
	SessionID     string  `json:"sessionId"`
	Action        string  `json:"action"`
	PayloadSHA256 string  `json:"payloadSha256"`
	State         string  `json:"state"`
	EvidenceType  string  `json:"evidenceType"`
	TurnID        *string `json:"turnId"`
	SourceEventID *string `json:"sourceEventId"`
	ErrorCode     *string `json:"errorCode"`
	ErrorMessage  *string `json:"errorMessage"`
	CreatedAtMs   int64   `json:"createdAtMs"`
	UpdatedAtMs   int64   `json:"updatedAtMs"`
}

var (
	ErrIdempotencyConflict = errors.New("commandId already exists with different payload")
	ErrReceiptNotFound     = errors.New("receipt not found")
	ErrInvalidEvidence     = errors.New("executed state requires verifiable execution evidence and correlation ID")
)

type ReceiptStore struct {
	mu      sync.Mutex
	path    string
	records map[string]*ReceiptRecord // key = machineId|deviceId|commandId
	byCmdID map[string][]*ReceiptRecord
	hub     *EventHub
}

type receiptsFile struct {
	Version  int              `json:"version"`
	Receipts []*ReceiptRecord `json:"receipts"`
}

func receiptKey(machineID, deviceID, commandID string) string {
	return machineID + "|" + deviceID + "|" + commandID
}

func LoadReceiptStore(dir string, hub *EventHub) (*ReceiptStore, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	rs := &ReceiptStore{
		path:    filepath.Join(dir, "receipts.json"),
		records: map[string]*ReceiptRecord{},
		byCmdID: map[string][]*ReceiptRecord{},
		hub:     hub,
	}
	raw, err := os.ReadFile(rs.path)
	if err != nil {
		if os.IsNotExist(err) {
			return rs, nil
		}
		return nil, err
	}
	var rf receiptsFile
	if err := json.Unmarshal(raw, &rf); err != nil {
		return rs, nil
	}
	for _, r := range rf.Receipts {
		if r == nil || r.CommandID == "" {
			continue
		}
		k := receiptKey(r.MachineID, r.DeviceID, r.CommandID)
		rs.records[k] = r
		rs.byCmdID[r.CommandID] = append(rs.byCmdID[r.CommandID], r)
	}
	return rs, nil
}

func (rs *ReceiptStore) persistLocked() error {
	list := make([]*ReceiptRecord, 0, len(rs.records))
	for _, r := range rs.records {
		list = append(list, r)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].CreatedAtMs < list[j].CreatedAtMs })
	if len(list) > maxPersistedReceipts {
		drop := list[:len(list)-maxPersistedReceipts]
		list = list[len(list)-maxPersistedReceipts:]
		for _, d := range drop {
			delete(rs.records, receiptKey(d.MachineID, d.DeviceID, d.CommandID))
		}
		rs.rebuildIndexLocked()
	}
	b, err := json.Marshal(receiptsFile{Version: 2, Receipts: list})
	if err != nil {
		return err
	}
	return writeFileAtomic(rs.path, b, 0600)
}

func (rs *ReceiptStore) rebuildIndexLocked() {
	rs.byCmdID = map[string][]*ReceiptRecord{}
	for _, r := range rs.records {
		rs.byCmdID[r.CommandID] = append(rs.byCmdID[r.CommandID], r)
	}
}

func canonicalPayloadHash(v any) string {
	b, _ := json.Marshal(v)
	sum := sha256.Sum256(b)
	return hex.EncodeToString(sum[:])
}

// Reserve persists an idempotent command placeholder BEFORE forwarding upstream (P0-04).
// Returns (receipt, replayed, error). Same key with different payloadSha256 returns ErrIdempotencyConflict.
func (rs *ReceiptStore) Reserve(machineID, deviceID, commandID, agent, sessionID, action, payloadHash string) (ReceiptRecord, bool, error) {
	rs.mu.Lock()
	defer rs.mu.Unlock()
	k := receiptKey(machineID, deviceID, commandID)
	if existing, ok := rs.records[k]; ok {
		if existing.PayloadSHA256 != payloadHash || existing.Agent != agent || existing.SessionID != sessionID || existing.Action != action {
			return ReceiptRecord{}, false, ErrIdempotencyConflict
		}
		return *existing, true, nil
	}
	now := time.Now().UnixMilli()
	rec := &ReceiptRecord{
		CommandID:     commandID,
		MachineID:     machineID,
		DeviceID:      deviceID,
		Agent:         agent,
		SessionID:     sessionID,
		Action:        action,
		PayloadSHA256: payloadHash,
		State:         "command-sent",
		EvidenceType:  "transport_ack",
		CreatedAtMs:   now,
		UpdatedAtMs:   now,
	}
	rs.records[k] = rec
	rs.byCmdID[commandID] = append(rs.byCmdID[commandID], rec)
	if err := rs.persistLocked(); err != nil {
		delete(rs.records, k)
		rs.rebuildIndexLocked()
		return ReceiptRecord{}, false, err
	}
	cp := *rec
	rs.emitLocked(cp)
	return cp, false, nil
}

// ValidateReceiptEvidence enforces P0-04 honest evidence rules:
// - queued / hook_claimed / approval_recorded / agent_accepted / turn_started CANNOT produce "executed".
// - "executed" MUST carry execution evidenceType AND a non-empty turnId or sourceEventId.
func ValidateReceiptEvidence(state, evidenceType, turnID, sourceEventID string) error {
	switch state {
	case "command-sent", "accepted", "rejected", "failed", "unknown":
		return nil
	case "executed":
		switch evidenceType {
		case "turn_completed", "turn_interrupted", "tool_exited", "artifact_written":
			if turnID == "" && sourceEventID == "" {
				return ErrInvalidEvidence
			}
			return nil
		default:
			return ErrInvalidEvidence
		}
	default:
		return errors.New("invalid receipt state")
	}
}

func strPtrOrNil(s string) *string {
	if s == "" {
		return nil
	}
	v := s
	return &v
}

// Update advances a persisted receipt with verifiable evidence and broadcasts an SSE receipt event.
func (rs *ReceiptStore) Update(machineID, deviceID, commandID, state, evidenceType, turnID, sourceEventID, errCode, errMsg string) (ReceiptRecord, error) {
	if err := ValidateReceiptEvidence(state, evidenceType, turnID, sourceEventID); err != nil {
		return ReceiptRecord{}, err
	}
	rs.mu.Lock()
	defer rs.mu.Unlock()
	k := receiptKey(machineID, deviceID, commandID)
	rec, ok := rs.records[k]
	if !ok {
		return ReceiptRecord{}, ErrReceiptNotFound
	}
	rec.State = state
	rec.EvidenceType = evidenceType
	if turnID != "" {
		rec.TurnID = strPtrOrNil(turnID)
	}
	if sourceEventID != "" {
		rec.SourceEventID = strPtrOrNil(sourceEventID)
	}
	if errCode != "" {
		rec.ErrorCode = strPtrOrNil(errCode)
	}
	if errMsg != "" {
		rec.ErrorMessage = strPtrOrNil(brief(errMsg, 256))
	}
	rec.UpdatedAtMs = time.Now().UnixMilli()
	if err := rs.persistLocked(); err != nil {
		return ReceiptRecord{}, err
	}
	cp := *rec
	rs.emitLocked(cp)
	return cp, nil
}

func (rs *ReceiptStore) emitLocked(rec ReceiptRecord) {
	if rs.hub == nil {
		return
	}
	var payload map[string]any
	b, _ := json.Marshal(rec)
	_ = json.Unmarshal(b, &payload)
	go func() {
		rs.hub.Publish("summary", rec.Agent, rec.SessionID, "receipt", payload)
		rs.hub.Publish("focus", rec.Agent, rec.SessionID, "receipt", payload)
	}()
}

// Get retrieves a receipt scoped to deviceID (or any device when allowAdmin is true).
func (rs *ReceiptStore) Get(machineID, deviceID, commandID string, allowAdmin bool) (ReceiptRecord, bool) {
	rs.mu.Lock()
	defer rs.mu.Unlock()
	if rec, ok := rs.records[receiptKey(machineID, deviceID, commandID)]; ok {
		return *rec, true
	}
	if allowAdmin {
		if list := rs.byCmdID[commandID]; len(list) > 0 {
			return *list[len(list)-1], true
		}
	}
	return ReceiptRecord{}, false
}

// Recent returns the most recent receipts visible to deviceID (optionally filtered by agent & sessionID).
func (rs *ReceiptStore) Recent(deviceID, agent, sessionID string, allowAdmin bool, limit int) []ReceiptRecord {
	rs.mu.Lock()
	defer rs.mu.Unlock()
	out := make([]ReceiptRecord, 0, min(limit, len(rs.records)))
	for _, r := range rs.records {
		if !allowAdmin && r.DeviceID != deviceID {
			continue
		}
		if agent != "" && r.Agent != agent {
			continue
		}
		if sessionID != "" && r.SessionID != sessionID {
			continue
		}
		out = append(out, *r)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].UpdatedAtMs > out[j].UpdatedAtMs })
	if len(out) > limit {
		out = out[:limit]
	}
	return out
}
