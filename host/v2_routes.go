package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	pairBodyLimit    = 16 << 10 // 16 KiB
	commandBodyLimit = 1 << 20  // 1 MiB
)

type pairRateLimiter struct {
	mu      sync.Mutex
	buckets map[string][]time.Time
}

func newPairRateLimiter() *pairRateLimiter {
	return &pairRateLimiter{buckets: map[string][]time.Time{}}
}

func (rl *pairRateLimiter) allow(ip string, now time.Time) bool {
	if rl == nil {
		return true
	}
	rl.mu.Lock()
	defer rl.mu.Unlock()
	cutoff := now.Add(-time.Minute)
	hist := rl.buckets[ip]
	kept := hist[:0]
	for _, ts := range hist {
		if ts.After(cutoff) {
			kept = append(kept, ts)
		}
	}
	if len(kept) >= 40 {
		rl.buckets[ip] = kept
		return false
	}
	rl.buckets[ip] = append(kept, now)
	return true
}

// MachineInfo matches protocol/v2/schema.json#/$defs/MachineInfo.
type MachineInfo struct {
	MachineID      string        `json:"machineId"`
	Alias          string        `json:"alias"`
	OS             string        `json:"os"`
	Arch           string        `json:"arch"`
	Epoch          string        `json:"epoch"`
	TransportState string        `json:"transportState"`
	ServeStatus    ServeStatus   `json:"serveStatus"`
	Agents         []AgentStatus `json:"agents"`
	ServerTimeMs   int64         `json:"serverTimeMs"`
}

// AgentStatus matches protocol/v2/schema.json#/$defs/AgentStatus.
type AgentStatus struct {
	Agent        string   `json:"agent"`
	AgentState   string   `json:"agentState"`
	Capabilities []string `json:"capabilities"`
	Reason       string   `json:"reason,omitempty"`
	LeaseID      string   `json:"leaseId,omitempty"`
	SessionCount int      `json:"sessionCount"`
	HookBadge    string   `json:"hookBadge,omitempty"`
}

// SessionSummary matches protocol/v2/schema.json#/$defs/SessionSummary.
type SessionSummary struct {
	MachineID        string   `json:"machineId"`
	Agent            string   `json:"agent"`
	SessionID        string   `json:"sessionId"`
	Title            string   `json:"title"`
	Cwd              string   `json:"cwd,omitempty"`
	AgentState       string   `json:"agentState"`
	Capabilities     []string `json:"capabilities"`
	UnreadCount      int      `json:"unreadCount"`
	PendingApprovals int      `json:"pendingApprovals"`
	HasTaskBadge     bool     `json:"hasTaskBadge"`
	HookState        string   `json:"hookState"`
	UpdatedAtMs      int64    `json:"updatedAtMs"`
	LastPreview      string   `json:"lastPreview,omitempty"`
}

// HomeSnapshot matches protocol/v2/schema.json#/$defs/HomeSnapshot.
type HomeSnapshot struct {
	Watermark Watermark        `json:"watermark"`
	Machine   MachineInfo      `json:"machine"`
	Sessions  []SessionSummary `json:"sessions"`
	Approvals []ApprovalItem   `json:"approvals"`
	Receipts  []ReceiptRecord  `json:"receipts"`
}

// SessionSnapshot matches protocol/v2/schema.json#/$defs/SessionSnapshot.
type SessionSnapshot struct {
	Watermark         Watermark       `json:"watermark"`
	Session           SessionSummary  `json:"session"`
	ActiveParams      map[string]any  `json:"activeParams,omitempty"`
	Artifacts         []ArtifactRef   `json:"artifacts,omitempty"`
	Blocks            []ReadingBlock  `json:"blocks"`
	HistoryTailOffset string          `json:"historyTailOffset"`
	HasEarlierHistory bool            `json:"hasEarlierHistory"`
	Approvals         []ApprovalItem  `json:"approvals"`
	Receipts          []ReceiptRecord `json:"receipts"`
}

// CommandRequest matches protocol/v2/schema.json#/$defs/CommandRequest.
type CommandRequest struct {
	CommandID      string         `json:"commandId"`
	MachineID      string         `json:"machineId"`
	Agent          string         `json:"agent"`
	SessionID      string         `json:"sessionId"`
	Action         string         `json:"action"`
	TurnID         string         `json:"turnId,omitempty"`
	ContentVersion string         `json:"contentVersion,omitempty"`
	Payload        CommandPayload `json:"payload"`
}

type CommandPayload struct {
	Text            string     `json:"text,omitempty"`
	ArtifactID      string     `json:"artifactId,omitempty"`
	Version         string     `json:"version,omitempty"`
	ByteRange       *ByteRange `json:"byteRange,omitempty"`
	Quote           string     `json:"quote,omitempty"`
	Comment         string     `json:"comment,omitempty"`
	Model           string     `json:"model,omitempty"`
	ReasoningEffort string     `json:"reasoningEffort,omitempty"`
	SandboxPolicy   string     `json:"sandboxPolicy,omitempty"`
}

type ByteRange struct {
	Start int `json:"start"`
	End   int `json:"end"`
}

func writeV2JSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("X-AW-Server-Time-Ms", strconv.FormatInt(time.Now().UnixMilli(), 10))
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeV2Error(w http.ResponseWriter, status int, code, msg string, details map[string]any) {
	obj := map[string]any{"code": code, "message": msg}
	if details != nil {
		obj["details"] = details
	}
	writeV2JSON(w, status, obj)
}

func normalizeAgentKind(agent string) string {
	switch strings.ToLower(strings.TrimSpace(agent)) {
	case "codex":
		return "codex"
	case "antigravity":
		return "antigravity"
	case "dsh":
		return "dsh"
	case "system":
		return "system"
	default:
		return "unknown"
	}
}

func validateV2HostHeader(host string) bool {
	if host == "" {
		return true
	}
	h := host
	if parsedHost, _, err := net.SplitHostPort(host); err == nil {
		h = parsedHost
	}
	h = strings.ToLower(strings.Trim(h, "[]"))
	if h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "example.com" {
		return true
	}
	if strings.HasSuffix(h, ".ts.net") {
		return true
	}
	return false
}

// InitV2 initializes all Protocol v2 subsystems inside dataDir (fail-closed on identity corruption).
func (h *Host) InitV2(dataDir string) error {
	if dataDir == "" {
		d, err := watchingDataDir()
		if err != nil {
			return err
		}
		dataDir = d
	}
	id, err := LoadOrInitIdentity(dataDir)
	if err != nil {
		return err
	}
	hub := NewEventHub(id.MachineID)
	reg, err := LoadDeviceRegistry(dataDir, func(deviceID string) {
		hub.DisconnectDevice(deviceID)
	})
	if err != nil {
		return err
	}
	receipts, err := LoadReceiptStore(dataDir, hub)
	if err != nil {
		return err
	}
	approvals, err := LoadApprovalStore(dataDir, hub, receipts)
	if err != nil {
		return err
	}
	adminAuth, err := InitLocalAdminAuth(dataDir)
	if err != nil {
		return err
	}
	h.dataDir = dataDir
	h.identity = id
	h.devices = reg
	h.hub = hub
	h.pairing = NewPairingManager(id, reg, hub.Epoch)
	h.receipts = receipts
	h.approvals = approvals
	h.artifacts = NewArtifactRegistry(dataDir, hub)
	h.dshBridge = NewDSHBridge(dataDir, hub)
	h.agQueue = LoadAGHookQueue(dataDir, receipts)
	h.localAdmin = adminAuth
	h.pairLimit = newPairRateLimiter()
	h.tailPos = map[string]int64{}
	return nil
}

func (h *Host) CloseV2() {
	if h.localAdmin != nil {
		h.localAdmin.Close()
	}
	if h.adminSock != nil {
		_ = h.adminSock.Close()
	}
	if h.dataDir != "" {
		_ = os.Remove(filepath.Join(h.dataDir, "admin.sock"))
	}
}

type resolvedSession struct {
	project   *Project
	log       Log
	agent     string
	sessionID string
	cwd       string
	target    Target
}

func (h *Host) resolveSession(agent, sessionID string) (*resolvedSession, bool) {
	wantAgent := normalizeAgentKind(agent)
	for _, p := range h.allProjects() {
		for _, l := range p.logs {
			la := normalizeAgentKind(l.agent)
			if la != wantAgent {
				continue
			}
			sid := h.sessionIDFor(p, l)
			if sid == sessionID || l.key == sessionID || p.targets[l.key].ID == sessionID {
				cwd := p.Root
				if strings.HasPrefix(l.key, "a-") && !filepath.IsAbs(cwd) {
					cwd = ""
				}
				return &resolvedSession{
					project:   p,
					log:       l,
					agent:     la,
					sessionID: sid,
					cwd:       cwd,
					target:    p.targets[l.key],
				}, true
			}
		}
	}
	return nil, false
}

func (h *Host) sessionIDFor(p *Project, l Log) string {
	if t := p.targets[l.key]; t.ID != "" {
		return t.ID
	}
	return l.key
}

func (h *Host) sessionCapabilities(p *Project, l Log, agent string) (string, []string) {
	switch agent {
	case "codex":
		t := p.targets[l.key]
		if t.Kind == "resume" {
			if _, ok := resolveCodexBinary(); ok {
				return "live-connected", []string{"read", "send", "interrupt", "approve", "set_options"}
			}
		}
		return "history-only", []string{"read"}
	case "antigravity":
		t := p.targets[l.key]
		caps := []string{"read"}
		if p.Artifacts && t.ID != "" {
			caps = append(caps, "annotate")
		}
		if t.Kind == "queue" {
			caps = append(caps, "send")
			return "hook-pending", caps
		}
		return "history-only", caps
	case "dsh":
		if h.dshBridge != nil {
			state, caps, _, _ := h.dshBridge.Refresh()
			if state == "live-connected" {
				return state, caps
			}
		}
		return "history-only", []string{"read"}
	default:
		return "history-only", []string{"read"}
	}
}

func (h *Host) buildMachineInfo(ctx context.Context) MachineInfo {
	return h.buildMachineInfoWithEpoch(ctx, h.hub.Epoch())
}

func (h *Host) buildMachineInfoWithEpoch(ctx context.Context, epoch string) MachineInfo {
	serve := ServeStatus{Reason: "inspect skipped"}
	if h.serveOverride != nil {
		serve = *h.serveOverride
	} else if !h.skipTailscale {
		serve = InspectTailscale(ctx)
	}
	counts := map[string]int{"codex": 0, "antigravity": 0, "dsh": 0}
	codexInteractive := false
	agHookEnabled := false
	for _, p := range h.allProjects() {
		for _, l := range p.logs {
			a := normalizeAgentKind(l.agent)
			counts[a]++
			if a == "codex" && p.targets[l.key].Kind == "resume" {
				codexInteractive = true
			}
			if a == "antigravity" && p.targets[l.key].Kind == "queue" {
				agHookEnabled = true
			}
		}
	}

	codexState := "history-only"
	codexCaps := []string{"read"}
	codexReason := "no interactive codex thread configured"
	if _, ok := resolveCodexBinary(); ok {
		if codexInteractive {
			codexState = "live-connected"
			codexCaps = []string{"read", "send", "interrupt", "approve", "set_options"}
			codexReason = ""
		} else {
			codexState = "discovered"
			codexReason = "codex binary detected; history read-only until project configured"
		}
	}

	agState := "history-only"
	agCaps := []string{"read", "annotate"}
	agHookBadge := "none"
	if agHookEnabled {
		agState = "hook-pending"
		agCaps = []string{"read", "send", "annotate"}
		agHookBadge = "installed"
	}

	dshState := "history-only"
	dshCaps := []string{"read"}
	dshLease := ""
	dshReason := "Zstd read-only mode"
	if h.dshBridge != nil {
		dshState, dshCaps, dshLease, dshReason = h.dshBridge.Refresh()
	}

	return MachineInfo{
		MachineID:      h.identity.MachineID,
		Alias:          h.identity.Alias,
		OS:             currentOSType(),
		Arch:           runtime.GOARCH,
		Epoch:          epoch,
		TransportState: "live-connected",
		ServeStatus:    serve,
		Agents: []AgentStatus{
			{Agent: "codex", AgentState: codexState, Capabilities: codexCaps, Reason: codexReason, SessionCount: counts["codex"]},
			{Agent: "antigravity", AgentState: agState, Capabilities: agCaps, SessionCount: counts["antigravity"], HookBadge: agHookBadge},
			{Agent: "dsh", AgentState: dshState, Capabilities: dshCaps, Reason: dshReason, LeaseID: dshLease, SessionCount: counts["dsh"]},
		},
		ServerTimeMs: time.Now().UnixMilli(),
	}
}

func (h *Host) buildSessionSummary(p *Project, l Log) SessionSummary {
	agent := normalizeAgentKind(l.agent)
	sid := h.sessionIDFor(p, l)
	state, caps := h.sessionCapabilities(p, l, agent)

	title := l.agent
	preview := ""
	var updated int64
	if h.lib != nil && strings.HasPrefix(l.key, "a-") {
		if item := h.lib.current.Load().byKey[l.key]; item != nil {
			if th, ok := item.data["thread"].(object); ok {
				if s, ok := th["title"].(string); ok && s != "" {
					title = s
				}
				if s, ok := th["hint"].(string); ok {
					preview = s
				}
				if st, ok := th["stamp"].(int64); ok {
					updated = st
				}
			}
		}
	} else if l.valid() {
		card := l.card()
		if s, ok := card["title"].(string); ok && s != "" {
			title = s
		}
		if s, ok := card["hint"].(string); ok {
			preview = s
		}
		if st, ok := card["stamp"].(int64); ok {
			updated = st
		}
	}
	if updated == 0 {
		if fi, err := os.Stat(l.path); err == nil {
			updated = fi.ModTime().UnixMilli()
		}
	}

	hasTask := false
	hookState := "none"
	if agent == "antigravity" {
		hasTask = validArtifact(l, "task.md")
		if h.agQueue != nil {
			hookState = h.agQueue.HookState(p.targets[l.key].ID)
		}
		if hookState == "none" && p.targets[l.key].Kind == "queue" {
			p.mu.Lock()
			if w := p.work[l.key]; w != nil && w.State == "pending" {
				hookState = "pending"
			} else if ts := p.lastHook[l.key]; !ts.IsZero() && time.Since(ts) < 15*time.Minute {
				hookState = "connected"
			}
			p.mu.Unlock()
		}
	}
	pendingAppr := 0
	if h.approvals != nil {
		pendingAppr = h.approvals.PendingCount(agent, sid)
	}
	cwd := ""
	if filepath.IsAbs(p.Root) {
		cwd = p.Root
	}
	return SessionSummary{
		MachineID:        h.identity.MachineID,
		Agent:            agent,
		SessionID:        sid,
		Title:            brief(title, 240),
		Cwd:              brief(cwd, 512),
		AgentState:       state,
		Capabilities:     caps,
		UnreadCount:      0,
		PendingApprovals: pendingAppr,
		HasTaskBadge:     hasTask,
		HookState:        hookState,
		UpdatedAtMs:      updated,
		LastPreview:      brief(preview, 300),
	}
}

func (h *Host) serveV2(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	if h.identity == nil || h.devices == nil || h.hub == nil {
		writeV2Error(w, 503, "v2_not_initialized", "Protocol v2 subsystems are not initialized", nil)
		return
	}
	if r.Header.Get("Origin") != "" {
		writeV2Error(w, 403, "origin_rejected", "browser Origin header is not allowed", nil)
		return
	}
	if !validateV2HostHeader(r.Host) {
		writeV2Error(w, 403, "host_rejected", "Host header is not allowed", nil)
		return
	}

	path := r.URL.Path
	// Apply 32s deadline to all non-SSE endpoints; /v2/stream manages rolling 5s per-frame deadlines.
	if path != "/v2/stream" {
		rc := http.NewResponseController(w)
		_ = rc.SetWriteDeadline(time.Now().Add(32 * time.Second))
	}

	// 1. Public minimal liveness probe (zero secrets/hostnames).
	if path == "/v2/health" {
		if r.Method != http.MethodGet {
			writeV2Error(w, 405, "method_not_allowed", "GET required", nil)
			return
		}
		writeV2JSON(w, 200, map[string]any{"protocol": "v2", "ok": true})
		return
	}

	// 2. Unauthenticated atomic pairing endpoint (nonce + rate limit + 16 KiB cap).
	if path == "/v2/pair" {
		if r.Method != http.MethodPost {
			writeV2Error(w, 405, "method_not_allowed", "POST required", nil)
			return
		}
		ip, _, _ := net.SplitHostPort(r.RemoteAddr)
		if !h.pairLimit.allow(ip, time.Now()) {
			writeV2Error(w, 429, "rate_limited", "too many pairing attempts", nil)
			return
		}
		raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, pairBodyLimit))
		if err != nil {
			writeV2Error(w, 413, "body_too_large", "pair request exceeds 16 KiB limit", nil)
			return
		}
		var req PairRequest
		dec := json.NewDecoder(bytes.NewReader(raw))
		dec.DisallowUnknownFields()
		if err := dec.Decode(&req); err != nil {
			writeV2Error(w, 400, "invalid_json", "malformed PairRequest JSON", nil)
			return
		}
		res, status, code, msg := h.pairing.Redeem(req, time.Now())
		if status != 200 {
			logSafe(safeLogEntry{Level: "warn", Event: "v2_pair_failed", MachineIDShort: h.identity.ShortID(), Method: r.Method, Path: path, Status: status, LatencyMs: time.Since(start).Milliseconds(), ErrCode: code})
			writeV2Error(w, status, code, msg, nil)
			return
		}
		logSafe(safeLogEntry{Event: "v2_pair_ok", DeviceID: res.DeviceID, MachineIDShort: h.identity.ShortID(), Method: r.Method, Path: path, Status: 200, LatencyMs: time.Since(start).Milliseconds()})
		writeV2JSON(w, 200, res)
		return
	}

	// 3. Local-admin loopback IPC routes for THZH-Alice Cordis plugin #10.
	if strings.HasPrefix(path, "/v2/admin/") {
		if !h.localAdmin.VerifyRequest(r) {
			writeV2Error(w, 401, "local_admin_required", "loopback X-AW-Local-Admin authentication required", nil)
			return
		}
		h.serveV2LocalAdmin(w, r)
		return
	}

	// 4. Device-authenticated (or loopback local-admin for machine/devices) routes.
	isLocalAdmin := h.localAdmin.VerifyRequest(r)
	var dev *DeviceRecord
	var rawBody []byte
	if r.Method == http.MethodPost || r.Method == http.MethodPut || r.Method == http.MethodPatch {
		limit := int64(commandBodyLimit)
		if strings.HasPrefix(path, "/v2/approvals/") {
			limit = pairBodyLimit
		}
		var err error
		rawBody, err = io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
		if err != nil {
			writeV2Error(w, 413, "body_too_large", "request body exceeds limit", nil)
			return
		}
	}
	if !isLocalAdmin {
		var code, msg string
		dev, code, msg = h.devices.Authenticate(r, rawBody, time.Now())
		if dev == nil {
			logSafe(safeLogEntry{Level: "warn", Event: "v2_auth_denied", MachineIDShort: h.identity.ShortID(), Method: r.Method, Path: path, Status: 401, LatencyMs: time.Since(start).Milliseconds(), ErrCode: code})
			writeV2Error(w, 401, code, msg, nil)
			return
		}
	} else {
		dev = &DeviceRecord{
			DeviceID: "local-admin",
			ACL: DeviceACL{
				Agents:           []string{"codex", "antigravity", "dsh"},
				SessionAllowlist: []string{"*"},
				AllowWrite:       true,
				AllowApprove:     true,
				AllowDeviceAdmin: true,
			},
		}
	}

	switch {
	case path == "/v2/machine" && r.Method == http.MethodGet:
		writeV2JSON(w, 200, h.buildMachineInfo(r.Context()))
		return

	case path == "/v2/devices" && r.Method == http.MethodGet:
		if !dev.ACL.AllowDeviceAdmin {
			writeV2Error(w, 403, "admin_required", "device does not have allowDeviceAdmin permission", nil)
			return
		}
		writeV2JSON(w, 200, map[string]any{"devices": h.devices.List()})
		return

	case strings.HasPrefix(path, "/v2/devices/") && r.Method == http.MethodDelete:
		if !dev.ACL.AllowDeviceAdmin {
			writeV2Error(w, 403, "admin_required", "device does not have allowDeviceAdmin permission", nil)
			return
		}
		targetID := strings.TrimPrefix(path, "/v2/devices/")
		ok, err := h.devices.Revoke(targetID)
		if err != nil {
			writeV2Error(w, 500, "revoke_failed", "failed to persist revocation", nil)
			return
		}
		if !ok {
			writeV2Error(w, 404, "device_not_found", "device not found", nil)
			return
		}
		writeV2JSON(w, 200, map[string]any{"revoked": true, "deviceId": targetID})
		return

	case path == "/v2/home" && r.Method == http.MethodGet:
		var snap HomeSnapshot
		h.hub.SnapshotAtomically("summary", "", "", func(wm Watermark) {
			sessions := make([]SessionSummary, 0)
			for _, p := range h.allProjects() {
				for _, l := range p.logs {
					a := normalizeAgentKind(l.agent)
					sid := h.sessionIDFor(p, l)
					if !dev.canAccessAgent(a) || !dev.canAccessSession(sid) {
						continue
					}
					sessions = append(sessions, h.buildSessionSummary(p, l))
				}
			}
			snap = HomeSnapshot{
				Watermark: wm,
				Machine:   h.buildMachineInfoWithEpoch(r.Context(), wm.Epoch),
				Sessions:  sessions,
				Approvals: h.approvals.List(dev, "", ""),
				Receipts:  h.receipts.Recent(dev.DeviceID, "", "", dev.ACL.AllowDeviceAdmin, 64),
			}
		})
		writeV2JSON(w, 200, snap)
		return

	case path == "/v2/stream" && r.Method == http.MethodGet:
		h.hub.ServeSSE(w, r, dev)
		return

	case strings.HasPrefix(path, "/v2/sessions/") && r.Method == http.MethodGet:
		h.handleV2SessionGet(w, r, dev)
		return

	case path == "/v2/commands" && r.Method == http.MethodPost:
		h.handleV2Commands(w, r, dev, rawBody)
		return

	case strings.HasPrefix(path, "/v2/receipts/") && r.Method == http.MethodGet:
		cmdID := strings.TrimPrefix(path, "/v2/receipts/")
		rec, ok := h.receipts.Get(h.identity.MachineID, dev.DeviceID, cmdID, dev.ACL.AllowDeviceAdmin)
		if !ok {
			writeV2Error(w, 404, "receipt_not_found", "receipt not found", nil)
			return
		}
		writeV2JSON(w, 200, rec)
		return

	case strings.HasPrefix(path, "/v2/approvals/") && strings.HasSuffix(path, "/decide") && r.Method == http.MethodPost:
		if !dev.ACL.AllowApprove {
			writeV2Error(w, 403, "approve_denied", "device ACL does not allow approvals", nil)
			return
		}
		approvalID := strings.TrimSuffix(strings.TrimPrefix(path, "/v2/approvals/"), "/decide")
		var req ApprovalDecideRequest
		dec := json.NewDecoder(bytes.NewReader(rawBody))
		dec.DisallowUnknownFields()
		if err := dec.Decode(&req); err != nil {
			writeV2Error(w, 400, "invalid_json", "malformed ApprovalDecideRequest", nil)
			return
		}
		item, rec, err := h.approvals.Decide(approvalID, dev.DeviceID, req, time.Now())
		if err != nil {
			var already *AlreadyDecidedError
			switch {
			case errors.As(err, &already):
				writeV2Error(w, 409, "already_decided", err.Error(), map[string]any{
					"winnerDeviceId": already.WinnerDeviceID,
					"decision":       already.Decision,
				})
			case errors.Is(err, ErrApprovalNotFound):
				writeV2Error(w, 404, "approval_not_found", err.Error(), nil)
			case errors.Is(err, ErrApprovalExpired):
				writeV2Error(w, 409, "approval_expired", err.Error(), nil)
			case errors.Is(err, ErrApprovalStale):
				writeV2Error(w, 409, "stale_approval", err.Error(), nil)
			default:
				writeV2Error(w, 400, "invalid_approval", err.Error(), nil)
			}
			return
		}
		writeV2JSON(w, 200, map[string]any{"approval": item, "receipt": rec})
		return

	case strings.HasPrefix(path, "/v2/artifacts/") && r.Method == http.MethodGet:
		artifactID := strings.TrimPrefix(path, "/v2/artifacts/")
		ref, text, annos, status, code, err := h.artifacts.Read(artifactID, dev)
		if err != nil {
			writeV2Error(w, status, code, err.Error(), nil)
			return
		}
		writeV2JSON(w, 200, map[string]any{
			"artifact":    ref,
			"text":        text,
			"annotations": annos,
		})
		return
	}

	writeV2Error(w, 404, "not_found", "unknown v2 endpoint", nil)
}

func (h *Host) handleV2SessionGet(w http.ResponseWriter, r *http.Request, dev *DeviceRecord) {
	rest := strings.TrimPrefix(r.URL.Path, "/v2/sessions/")
	parts := strings.Split(rest, "/")
	if len(parts) != 3 {
		writeV2Error(w, 404, "not_found", "expected /v2/sessions/{agent}/{sessionId}/{snapshot|history|diff}", nil)
		return
	}
	agent := normalizeAgentKind(parts[0])
	sessionID := parts[1]
	action := parts[2]
	if !dev.canAccessAgent(agent) || !dev.canAccessSession(sessionID) {
		writeV2Error(w, 403, "acl_denied", "device ACL denies access to this session", nil)
		return
	}
	rs, ok := h.resolveSession(agent, sessionID)
	if !ok {
		writeV2Error(w, 404, "session_not_found", "session not found", nil)
		return
	}

	switch action {
	case "snapshot":
		var snap SessionSnapshot
		var readErr error
		h.hub.SnapshotAtomically("focus", agent, rs.sessionID, func(wm Watermark) {
			hist, watermarkH, err := rs.log.readV2History(h.identity.MachineID, agent, rs.sessionID, -1, 64)
			if err != nil {
				readErr = err
				return
			}
			var artRefs []ArtifactRef
			if agent == "antigravity" && rs.target.ID != "" && rs.project.Artifacts {
				artRoot := filepath.Dir(filepath.Dir(filepath.Dir(rs.log.path)))
				artRefs = h.artifacts.RegisterSessionArtifacts(agent, rs.sessionID, artRoot)
			}
			activeParams := map[string]any{}
			if agent == "codex" {
				c := rs.log.card()
				if m, ok := c["model"].(string); ok && m != "" {
					activeParams["model"] = m
				}
				if ef, ok := c["effort"].(string); ok && ef != "" {
					activeParams["reasoningEffort"] = ef
				}
				if rs.target.Scope != "" {
					activeParams["sandboxPolicy"] = rs.target.Scope
				}
			}
			snap = SessionSnapshot{
				Watermark:         wm,
				Session:           h.buildSessionSummary(rs.project, rs.log),
				ActiveParams:      activeParams,
				Artifacts:         artRefs,
				Blocks:            hist.Blocks,
				HistoryTailOffset: strconv.FormatInt(watermarkH, 10),
				HasEarlierHistory: hist.HasMore,
				Approvals:         h.approvals.List(dev, agent, rs.sessionID),
				Receipts:          h.receipts.Recent(dev.DeviceID, agent, rs.sessionID, dev.ACL.AllowDeviceAdmin, 32),
			}
		})
		if readErr != nil {
			writeV2Error(w, 409, "session_unreadable", "session log unreadable or replaced", nil)
			return
		}
		writeV2JSON(w, 200, snap)

	case "history":
		q := r.URL.Query()
		before := int64(-1)
		if bStr := strings.TrimSpace(q.Get("before")); bStr != "" {
			v, err := strconv.ParseInt(bStr, 10, 64)
			if err != nil || v < 0 {
				writeV2Error(w, 400, "invalid_before", "before must be a non-negative byte offset", nil)
				return
			}
			before = v
		}
		limit := 32
		if lStr := strings.TrimSpace(q.Get("limit")); lStr != "" {
			if v, err := strconv.Atoi(lStr); err == nil && v > 0 && v <= 128 {
				limit = v
			}
		}
		hist, _, err := rs.log.readV2History(h.identity.MachineID, agent, rs.sessionID, before, limit)
		if err != nil {
			writeV2Error(w, 409, "history_unreadable", "session history unreadable", nil)
			return
		}
		writeV2JSON(w, 200, hist)

	case "diff":
		filePath := r.URL.Query().Get("file")
		if filePath == "" || !safe(filePath) {
			writeV2Error(w, 400, "invalid_file", "valid tracked file path required", nil)
			return
		}
		rawDiff, err := rs.project.readFile(filePath, true)
		if err != nil {
			writeV2Error(w, 404, "diff_unavailable", err.Error(), nil)
			return
		}
		if rawDiff == "没有未提交改动" {
			rawDiff = ""
		}
		writeV2JSON(w, 200, ParseNumberedDiff(rs.project.Root, filePath, rawDiff, 400))

	default:
		writeV2Error(w, 404, "not_found", "unknown session sub-resource", nil)
	}
}

func (h *Host) handleV2Commands(w http.ResponseWriter, r *http.Request, dev *DeviceRecord, rawBody []byte) {
	if !dev.ACL.AllowWrite {
		writeV2Error(w, 403, "write_denied", "device ACL does not allow write commands", nil)
		return
	}
	var req CommandRequest
	dec := json.NewDecoder(bytes.NewReader(rawBody))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		writeV2Error(w, 400, "invalid_json", "malformed CommandRequest", nil)
		return
	}
	if len(req.CommandID) < 8 || len(req.CommandID) > 128 {
		writeV2Error(w, 400, "invalid_command_id", "commandId must be 8..128 chars", nil)
		return
	}
	if req.MachineID != h.identity.MachineID {
		writeV2Error(w, 409, "machine_mismatch", "command machineId does not match this host", nil)
		return
	}
	agent := normalizeAgentKind(req.Agent)
	if agent != "codex" && agent != "antigravity" && agent != "dsh" {
		writeV2Error(w, 400, "invalid_agent", "agent must be codex, antigravity, or dsh", nil)
		return
	}
	if !dev.canAccessAgent(agent) || !dev.canAccessSession(req.SessionID) {
		writeV2Error(w, 403, "acl_denied", "device ACL denies this agent or session", nil)
		return
	}

	// P0-04: Persist idempotent placeholder receipt BEFORE forwarding upstream.
	payloadHash := canonicalPayloadHash(req.Payload)
	rec, replayed, err := h.receipts.Reserve(h.identity.MachineID, dev.DeviceID, req.CommandID, agent, req.SessionID, req.Action, payloadHash)
	if err != nil {
		if errors.Is(err, ErrIdempotencyConflict) {
			writeV2Error(w, 409, "idempotency_conflict", err.Error(), nil)
			return
		}
		writeV2Error(w, 500, "receipt_persist_failed", "could not persist command receipt", nil)
		return
	}
	if replayed {
		writeV2JSON(w, 200, rec)
		return
	}

	// Dispatch by agent & action.
	switch {
	case req.Action == "annotate" && agent == "antigravity":
		if req.Payload.ArtifactID == "" || req.Payload.Version == "" || req.Payload.ByteRange == nil {
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "invalid_annotation", "artifactId, version, and byteRange are required")
			writeV2Error(w, 400, "invalid_annotation", "artifactId, version, and byteRange are required", nil)
			return
		}
		anno, curVer, err := h.artifacts.Annotate(
			req.Payload.ArtifactID,
			req.Payload.Version,
			req.Payload.ByteRange.Start,
			req.Payload.ByteRange.End,
			req.Payload.Quote,
			req.Payload.Comment,
			dev.DeviceID,
		)
		if err != nil {
			if errors.Is(err, ErrVersionConflict) {
				_, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "version_conflict", err.Error())
				writeV2Error(w, 409, "version_conflict", err.Error(), map[string]any{"currentVersion": curVer})
				return
			}
			_, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "failed", "failed", "", "", "annotate_failed", err.Error())
			writeV2Error(w, 400, "annotate_failed", err.Error(), nil)
			return
		}
		rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "executed", "artifact_written", "", anno.ID, "", "")
		writeV2JSON(w, 200, rec)
		return

	case agent == "antigravity" && req.Action == "send":
		if strings.TrimSpace(req.Payload.Text) == "" {
			_, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "empty_text", "message text required")
			writeV2Error(w, 400, "empty_text", "message text required", nil)
			return
		}
		rs, ok := h.resolveSession(agent, req.SessionID)
		if !ok || rs.target.Kind != "queue" {
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "hook_not_enabled", "Antigravity session is history-only or PreInvocation hook is not enabled")
			writeV2JSON(w, 409, rec)
			return
		}
		if err := h.agQueue.Enqueue(AGHookQueueItem{
			CommandID:      req.CommandID,
			MachineID:      h.identity.MachineID,
			DeviceID:       dev.DeviceID,
			ConversationID: rs.target.ID,
			TranscriptPath: rs.log.path,
			WorkspacePath:  rs.project.Root,
			Text:           req.Payload.Text,
		}); err != nil {
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "failed", "failed", "", "", "queue_failed", err.Error())
			writeV2JSON(w, 500, rec)
			return
		}
		// P0-04: queued != executed!
		rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "accepted", "queued", "", "ag_queue_"+req.CommandID, "", "")
		writeV2JSON(w, 200, rec)
		return

	case agent == "dsh":
		res, err := h.dshBridge.Dispatch(r.Context(), req.SessionID, req.Action, req.CommandID, map[string]any{
			"text":   req.Payload.Text,
			"turnId": req.TurnID,
		})
		if err != nil {
			state := res.State
			if state == "" {
				state = "rejected"
			}
			evType := res.EvidenceType
			if evType == "" {
				evType = "rejected"
			}
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, state, evType, res.TurnID, res.SourceEventID, res.ErrorCode, err.Error())
			status := 409
			if state == "unknown" {
				status = 502
			}
			writeV2JSON(w, status, rec)
			return
		}
		rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, res.State, res.EvidenceType, res.TurnID, res.SourceEventID, res.ErrorCode, res.ErrorMessage)
		writeV2JSON(w, 200, rec)
		return

	case agent == "codex":
		rs, ok := h.resolveSession(agent, req.SessionID)
		if !ok || rs.target.Kind != "resume" {
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "codex_readonly", "Codex session is history-only; configure project for interactive mode")
			writeV2JSON(w, 409, rec)
			return
		}
		switch req.Action {
		case "send":
			fi, err := os.Stat(rs.log.path)
			if err != nil {
				rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "failed", "failed", "", "", "log_missing", "session log missing")
				writeV2JSON(w, 409, rec)
				return
			}
			var ctrl *Controls
			if req.Payload.Model != "" || req.Payload.ReasoningEffort != "" {
				ctrl = &Controls{Model: req.Payload.Model, Effort: req.Payload.ReasoningEffort}
			}
			sendReq := Send{
				Text:     req.Payload.Text,
				Action:   "send",
				Rev:      revision(fi),
				Identity: rs.project.identity(rs.log),
				Nonce:    req.CommandID,
				Codex:    ctrl,
			}
			if err := rs.project.follow(rs.log, sendReq); err != nil {
				rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "codex_rejected", err.Error())
				writeV2JSON(w, 409, rec)
				return
			}
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "accepted", "agent_accepted", "", "codex_"+req.CommandID, "", "")
			writeV2JSON(w, 200, rec)
			return
		case "interrupt":
			sendReq := Send{
				Action:   "stop",
				Identity: rs.project.identity(rs.log),
				Nonce:    req.TurnID,
			}
			if err := rs.project.follow(rs.log, sendReq); err != nil {
				rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", req.TurnID, "", "interrupt_rejected", err.Error())
				writeV2JSON(w, 409, rec)
				return
			}
			// P0-04: interrupt stays accepted until turn_interrupted event matches original turnId!
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "accepted", "agent_accepted", req.TurnID, "interrupt_"+req.CommandID, "", "")
			writeV2JSON(w, 200, rec)
			return
		default:
			rec, _ = h.receipts.Update(h.identity.MachineID, dev.DeviceID, req.CommandID, "rejected", "rejected", "", "", "unsupported_action", "unsupported action for codex")
			writeV2JSON(w, 400, rec)
			return
		}
	}

	writeV2JSON(w, 200, rec)
}

func (h *Host) serveV2LocalAdmin(w http.ResponseWriter, r *http.Request) {
	path := r.URL.Path
	switch {
	case path == "/v2/admin/pair-uri" && r.Method == http.MethodPost:
		var body struct {
			BaseURL    string `json:"baseUrl"`
			TTLSeconds int    `json:"ttlSeconds"`
		}
		_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&body)
		baseURL := strings.TrimSpace(body.BaseURL)
		if baseURL == "" {
			st := h.buildMachineInfo(r.Context()).ServeStatus
			baseURL = st.HTTPSUrl
		}
		if baseURL == "" {
			writeV2Error(w, 400, "missing_base_url", "provide canonical https://<host>.ts.net baseUrl or configure Tailscale Serve", nil)
			return
		}
		ttl := 60 * time.Second
		if body.TTLSeconds > 0 && body.TTLSeconds <= 60 {
			ttl = time.Duration(body.TTLSeconds) * time.Second
		}
		bundle, err := h.pairing.CreatePairing(baseURL, ttl)
		if err != nil {
			writeV2Error(w, 400, "pair_uri_failed", err.Error(), nil)
			return
		}
		writeV2JSON(w, 200, bundle)
		return

	case path == "/v2/admin/serve" && r.Method == http.MethodGet:
		writeV2JSON(w, 200, h.buildMachineInfo(r.Context()).ServeStatus)
		return

	case path == "/v2/admin/machine" && r.Method == http.MethodGet:
		writeV2JSON(w, 200, h.buildMachineInfo(r.Context()))
		return

	case path == "/v2/admin/devices" && r.Method == http.MethodGet:
		writeV2JSON(w, 200, map[string]any{"devices": h.devices.List()})
		return

	case strings.HasPrefix(path, "/v2/admin/devices/") && r.Method == http.MethodDelete:
		targetID := strings.TrimPrefix(path, "/v2/admin/devices/")
		ok, err := h.devices.Revoke(targetID)
		if err != nil {
			writeV2Error(w, 500, "revoke_failed", err.Error(), nil)
			return
		}
		if !ok {
			writeV2Error(w, 404, "device_not_found", "device not found", nil)
			return
		}
		writeV2JSON(w, 200, map[string]any{"revoked": true, "deviceId": targetID})
		return
	}
	writeV2Error(w, 404, "not_found", "unknown local admin endpoint", nil)
}

// StartAdminSocket starts a private OS-local Unix domain socket at <dataDir>/admin.sock
// for THZH-Alice Cordis plugin #10 IPC (Attach/Supervise control plane).
func (h *Host) StartAdminSocket() error {
	if h.dataDir == "" {
		return errors.New("dataDir not initialized")
	}
	sockPath := filepath.Join(h.dataDir, "admin.sock")
	_ = os.Remove(sockPath)
	ln, err := net.Listen("unix", sockPath)
	if err != nil {
		return err
	}
	h.adminSock = ln
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go h.handleAdminConn(conn)
		}
	}()
	return nil
}

func (h *Host) handleAdminConn(conn net.Conn) {
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
	sc := bufio.NewScanner(io.LimitReader(conn, 64<<10))
	enc := json.NewEncoder(conn)
	if !sc.Scan() {
		return
	}
	var req struct {
		Action     string `json:"action"`
		BaseURL    string `json:"baseUrl,omitempty"`
		DeviceID   string `json:"deviceId,omitempty"`
		TTLSeconds int    `json:"ttlSeconds,omitempty"`
	}
	if err := json.Unmarshal(sc.Bytes(), &req); err != nil {
		_ = enc.Encode(map[string]any{"ok": false, "code": "invalid_json"})
		return
	}
	switch req.Action {
	case "health":
		_ = enc.Encode(map[string]any{"ok": true, "protocol": "v2"})
	case "machine":
		_ = enc.Encode(map[string]any{"ok": true, "machine": h.buildMachineInfo(context.Background())})
	case "serve":
		_ = enc.Encode(map[string]any{"ok": true, "serveStatus": h.buildMachineInfo(context.Background()).ServeStatus})
	case "devices":
		_ = enc.Encode(map[string]any{"ok": true, "devices": h.devices.List()})
	case "revoke":
		ok, err := h.devices.Revoke(req.DeviceID)
		if err != nil || !ok {
			_ = enc.Encode(map[string]any{"ok": false, "code": "revoke_failed"})
			return
		}
		_ = enc.Encode(map[string]any{"ok": true, "revoked": true, "deviceId": req.DeviceID})
	case "pair_uri":
		baseURL := req.BaseURL
		if baseURL == "" {
			baseURL = h.buildMachineInfo(context.Background()).ServeStatus.HTTPSUrl
		}
		ttl := 60 * time.Second
		if req.TTLSeconds > 0 && req.TTLSeconds <= 60 {
			ttl = time.Duration(req.TTLSeconds) * time.Second
		}
		bundle, err := h.pairing.CreatePairing(baseURL, ttl)
		if err != nil {
			_ = enc.Encode(map[string]any{"ok": false, "code": "pair_uri_failed", "message": err.Error()})
			return
		}
		_ = enc.Encode(map[string]any{"ok": true, "pairing": bundle})
	default:
		_ = enc.Encode(map[string]any{"ok": false, "code": "unknown_action"})
	}
}
