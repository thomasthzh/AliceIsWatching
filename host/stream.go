package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	ringMaxEvents    = 8192
	ringMaxBytes     = 16 << 20 // 16 MiB
	subQueueSize     = 128
	coalesceMaxWait  = 16 * time.Millisecond
	coalesceMaxBytes = 4096
	focusKeepalive   = 2 * time.Second
	summaryKeepalive = 15 * time.Second
	frameWriteLimit  = 5 * time.Second
)

// Watermark matches protocol/v2/schema.json#/$defs/Watermark.
type Watermark struct {
	MachineID string `json:"machineId"`
	Epoch     string `json:"epoch"`
	Seq       string `json:"seq"`
	Scope     string `json:"scope"`
	ScopeSeq  string `json:"scopeSeq"`
	Agent     string `json:"agent,omitempty"`
	SessionID string `json:"sessionId,omitempty"`
}

// StreamEvent matches protocol/v2/schema.json#/$defs/StreamEvent.
type StreamEvent struct {
	MachineID string         `json:"machineId"`
	Epoch     string         `json:"epoch"`
	Seq       string         `json:"seq"`
	Scope     string         `json:"scope"`
	ScopeSeq  string         `json:"scopeSeq"`
	Agent     string         `json:"agent"`
	SessionID string         `json:"sessionId,omitempty"`
	Type      string         `json:"type"`
	TSMs      int64          `json:"tsMs"`
	Payload   map[string]any `json:"payload"`
}

type ringEntry struct {
	seq      uint64
	scopeSeq uint64
	event    StreamEvent
	rawJSON  []byte
}

type streamSub struct {
	id        uint64
	deviceID  string
	acl       DeviceACL
	scope     string // "summary" | "focus"
	agent     string
	sessionID string
	ch        chan []byte
	closeOnce sync.Once
	closed    chan struct{}
}

func (s *streamSub) matches(ev StreamEvent) bool {
	if s.scope == "focus" {
		if ev.Scope != "focus" && ev.Type != "state" && ev.Type != "approval" && ev.Type != "receipt" {
			return false
		}
		if s.agent != "" && ev.Agent != s.agent && ev.Agent != "system" {
			return false
		}
		if s.sessionID != "" && ev.SessionID != "" && ev.SessionID != s.sessionID {
			return false
		}
	} else {
		// summary stream skips high-frequency focus text deltas.
		if ev.Type == "delta" && ev.Scope == "focus" {
			return false
		}
	}
	if ev.Agent != "system" && ev.Agent != "" && ev.Agent != "unknown" {
		if !containsStr(s.acl.Agents, ev.Agent) {
			return false
		}
	}
	if ev.SessionID != "" && !containsStr(s.acl.SessionAllowlist, "*") && !containsStr(s.acl.SessionAllowlist, ev.SessionID) {
		return false
	}
	return true
}

func containsStr(slice []string, target string) bool {
	for _, s := range slice {
		if s == target {
			return true
		}
	}
	return false
}

func (s *streamSub) terminate() {
	s.closeOnce.Do(func() {
		close(s.closed)
	})
}

type pendingDelta struct {
	agent      string
	sessionID  string
	itemID     string
	attemptID  string
	blockIndex int
	buf        strings.Builder
	timer      *time.Timer
}

// EventHub is the single-writer SSE event bus with bounded dual-cap ring buffer,
// scoped sequence counters, delta coalescing, and atomic watermark snapshots.
type EventHub struct {
	mu           sync.Mutex
	machineID    string
	epoch        uint64
	seq          uint64
	scopeSeq     map[string]uint64
	ring         []ringEntry
	ringBytes    int
	nextSubID    uint64
	subs         map[uint64]*streamSub
	pendingDelta map[string]*pendingDelta
	burstSeen    map[string]time.Time
}

func NewEventHub(machineID string) *EventHub {
	return &EventHub{
		machineID:    machineID,
		epoch:        uint64(time.Now().UnixMilli()),
		scopeSeq:     map[string]uint64{},
		ring:         make([]ringEntry, 0, 256),
		subs:         map[uint64]*streamSub{},
		pendingDelta: map[string]*pendingDelta{},
		burstSeen:    map[string]time.Time{},
	}
}

func scopeCounterKey(scope, agent, sessionID string) string {
	if scope == "focus" {
		return "focus|" + agent + "|" + sessionID
	}
	return "summary||"
}

func (hub *EventHub) Epoch() string {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	return strconv.FormatUint(hub.epoch, 10)
}

// BumpEpoch rotates the hub epoch (e.g. after major reset) so clients cleanly snapshot-resync.
func (hub *EventHub) BumpEpoch() string {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	hub.epoch++
	hub.ring = hub.ring[:0]
	hub.ringBytes = 0
	return strconv.FormatUint(hub.epoch, 10)
}

// SnapshotAtomically executes buildFn under the hub's lock so the returned snapshot
// and Watermark are strictly consistent (P0-05).
func (hub *EventHub) SnapshotAtomically(scope, agent, sessionID string, buildFn func(Watermark)) Watermark {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	// Flush any pending coalesced deltas for this session before taking snapshot.
	hub.flushDeltasLocked(agent, sessionID)
	key := scopeCounterKey(scope, agent, sessionID)
	wm := Watermark{
		MachineID: hub.machineID,
		Epoch:     strconv.FormatUint(hub.epoch, 10),
		Seq:       strconv.FormatUint(hub.seq, 10),
		Scope:     scope,
		ScopeSeq:  strconv.FormatUint(hub.scopeSeq[key], 10),
	}
	if scope == "focus" {
		wm.Agent = agent
		wm.SessionID = sessionID
	}
	if buildFn != nil {
		buildFn(wm)
	}
	return wm
}

func formatSSEFrame(ev StreamEvent, rawJSON []byte) []byte {
	var sb strings.Builder
	sb.Grow(len(rawJSON) + 64)
	sb.WriteString("id: ")
	sb.WriteString(ev.Epoch)
	sb.WriteByte(':')
	sb.WriteString(ev.Seq)
	sb.WriteByte(':')
	sb.WriteString(ev.ScopeSeq)
	sb.WriteString("\nevent: ")
	sb.WriteString(ev.Type)
	sb.WriteString("\ndata: ")
	sb.Write(rawJSON)
	sb.WriteString("\n\n")
	return []byte(sb.String())
}

// Publish emits a non-delta event, flushing any pending deltas for the same session first.
func (hub *EventHub) Publish(scope, agent, sessionID, evType string, payload map[string]any) StreamEvent {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	if evType != "delta" {
		hub.flushDeltasLocked(agent, sessionID)
	}
	return hub.emitLocked(scope, agent, sessionID, evType, payload)
}

// PublishDelta implements PROTOCOL_V2.md §5.1 coalescing:
// first delta of a burst flushes immediately; subsequent deltas coalesce up to 16ms or 4KiB.
func (hub *EventHub) PublishDelta(agent, sessionID, itemID, attemptID string, blockIndex int, textDelta string) {
	if textDelta == "" {
		return
	}
	hub.mu.Lock()
	defer hub.mu.Unlock()

	key := fmt.Sprintf("%s|%s|%s|%s|%d", agent, sessionID, itemID, attemptID, blockIndex)
	now := time.Now()
	last, seen := hub.burstSeen[key]
	hub.burstSeen[key] = now

	// First delta in a burst (idle > 50ms) flushes immediately.
	if !seen || now.Sub(last) > 50*time.Millisecond {
		if pd := hub.pendingDelta[key]; pd != nil {
			hub.flushSingleDeltaLocked(key, pd)
		}
		hub.emitLocked("focus", agent, sessionID, "delta", map[string]any{
			"itemId":     itemID,
			"attemptId":  attemptID,
			"blockIndex": blockIndex,
			"textDelta":  textDelta,
		})
		return
	}

	pd := hub.pendingDelta[key]
	if pd == nil {
		pd = &pendingDelta{
			agent:      agent,
			sessionID:  sessionID,
			itemID:     itemID,
			attemptID:  attemptID,
			blockIndex: blockIndex,
		}
		hub.pendingDelta[key] = pd
		pd.timer = time.AfterFunc(coalesceMaxWait, func() {
			hub.mu.Lock()
			defer hub.mu.Unlock()
			if cur := hub.pendingDelta[key]; cur == pd {
				hub.flushSingleDeltaLocked(key, pd)
			}
		})
	}
	pd.buf.WriteString(textDelta)
	if pd.buf.Len() >= coalesceMaxBytes {
		hub.flushSingleDeltaLocked(key, pd)
	}
}

func (hub *EventHub) flushDeltasLocked(agent, sessionID string) {
	for k, pd := range hub.pendingDelta {
		if (agent == "" || pd.agent == agent) && (sessionID == "" || pd.sessionID == sessionID) {
			hub.flushSingleDeltaLocked(k, pd)
		}
	}
}

func (hub *EventHub) flushSingleDeltaLocked(key string, pd *pendingDelta) {
	if pd.timer != nil {
		pd.timer.Stop()
	}
	delete(hub.pendingDelta, key)
	if pd.buf.Len() == 0 {
		return
	}
	hub.emitLocked("focus", pd.agent, pd.sessionID, "delta", map[string]any{
		"itemId":     pd.itemID,
		"attemptId":  pd.attemptID,
		"blockIndex": pd.blockIndex,
		"textDelta":  pd.buf.String(),
	})
}

func (hub *EventHub) emitLocked(scope, agent, sessionID, evType string, payload map[string]any) StreamEvent {
	hub.seq++
	key := scopeCounterKey(scope, agent, sessionID)
	hub.scopeSeq[key]++
	if payload == nil {
		payload = map[string]any{}
	}
	ev := StreamEvent{
		MachineID: hub.machineID,
		Epoch:     strconv.FormatUint(hub.epoch, 10),
		Seq:       strconv.FormatUint(hub.seq, 10),
		Scope:     scope,
		ScopeSeq:  strconv.FormatUint(hub.scopeSeq[key], 10),
		Agent:     agent,
		SessionID: sessionID,
		Type:      evType,
		TSMs:      time.Now().UnixMilli(),
		Payload:   payload,
	}
	raw, _ := json.Marshal(ev)
	frame := formatSSEFrame(ev, raw)

	hub.ring = append(hub.ring, ringEntry{
		seq:      hub.seq,
		scopeSeq: hub.scopeSeq[key],
		event:    ev,
		rawJSON:  raw,
	})
	hub.ringBytes += len(raw)
	for len(hub.ring) > ringMaxEvents || (hub.ringBytes > ringMaxBytes && len(hub.ring) > 1) {
		hub.ringBytes -= len(hub.ring[0].rawJSON)
		hub.ring = hub.ring[1:]
	}

	// Non-blocking fan-out: slow consumers are cleanly closed for resync.
	for id, sub := range hub.subs {
		if !sub.matches(ev) {
			continue
		}
		select {
		case sub.ch <- frame:
		default:
			sub.terminate()
			delete(hub.subs, id)
		}
	}
	return ev
}

// DisconnectDevice immediately severs all active SSE streams owned by deviceID (P0-01/P0-03).
func (hub *EventHub) DisconnectDevice(deviceID string) int {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	count := 0
	for id, sub := range hub.subs {
		if sub.deviceID == deviceID {
			sub.terminate()
			delete(hub.subs, id)
			count++
		}
	}
	return count
}

func (hub *EventHub) ActiveSubscribers() int {
	hub.mu.Lock()
	defer hub.mu.Unlock()
	return len(hub.subs)
}

type lastEventCursor struct {
	valid    bool
	epoch    uint64
	seq      uint64
	scopeSeq uint64
}

func parseLastEventID(raw string) lastEventCursor {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return lastEventCursor{}
	}
	parts := strings.Split(raw, ":")
	if len(parts) != 3 {
		return lastEventCursor{}
	}
	ep, e1 := strconv.ParseUint(parts[0], 10, 64)
	sq, e2 := strconv.ParseUint(parts[1], 10, 64)
	ss, e3 := strconv.ParseUint(parts[2], 10, 64)
	if e1 != nil || e2 != nil || e3 != nil {
		return lastEventCursor{}
	}
	return lastEventCursor{valid: true, epoch: ep, seq: sq, scopeSeq: ss}
}

// ServeSSE handles GET /v2/stream with scoped replay, snapshot_required handoff,
// rolling per-frame 5s write deadlines, and scope-specific keepalive timers.
func (hub *EventHub) ServeSSE(w http.ResponseWriter, r *http.Request, dev *DeviceRecord) {
	q := r.URL.Query()
	scope := q.Get("scope")
	if scope == "" {
		scope = "summary"
	}
	if scope != "summary" && scope != "focus" {
		writeV2Error(w, 400, "invalid_scope", "scope must be summary or focus", nil)
		return
	}
	agent := strings.ToLower(strings.TrimSpace(q.Get("agent")))
	sessionID := strings.TrimSpace(q.Get("sessionId"))
	if scope == "focus" {
		if agent == "" || sessionID == "" {
			writeV2Error(w, 400, "missing_focus_target", "focus stream requires agent and sessionId", nil)
			return
		}
		if !dev.canAccessAgent(agent) || !dev.canAccessSession(sessionID) {
			writeV2Error(w, 403, "acl_denied", "device ACL does not allow this agent or session", nil)
			return
		}
	}

	lastIDHeader := r.Header.Get("Last-Event-ID")
	if lastIDHeader == "" {
		lastIDHeader = q.Get("lastEventId")
	}
	cursor := parseLastEventID(lastIDHeader)

	sub := &streamSub{
		deviceID:  dev.DeviceID,
		acl:       dev.ACL,
		scope:     scope,
		agent:     agent,
		sessionID: sessionID,
		ch:        make(chan []byte, subQueueSize),
		closed:    make(chan struct{}),
	}

	var initialFrames [][]byte
	var snapshotReason string

	hub.mu.Lock()
	hub.nextSubID++
	sub.id = hub.nextSubID
	if lastIDHeader != "" {
		if !cursor.valid {
			snapshotReason = "invalid_cursor"
		} else if cursor.epoch != hub.epoch {
			snapshotReason = "epoch_mismatch"
		} else if cursor.seq > hub.seq {
			snapshotReason = "seq_out_of_range"
		} else if cursor.seq < hub.seq {
			var minSeq uint64 = hub.seq + 1
			if len(hub.ring) > 0 {
				minSeq = hub.ring[0].seq
			}
			if cursor.seq+1 < minSeq {
				snapshotReason = "ring_evicted"
			} else {
				for _, entry := range hub.ring {
					if entry.seq > cursor.seq && sub.matches(entry.event) {
						initialFrames = append(initialFrames, formatSSEFrame(entry.event, entry.rawJSON))
					}
				}
			}
		}
	}
	if snapshotReason != "" {
		key := scopeCounterKey(scope, agent, sessionID)
		ev := StreamEvent{
			MachineID: hub.machineID,
			Epoch:     strconv.FormatUint(hub.epoch, 10),
			Seq:       strconv.FormatUint(hub.seq, 10),
			Scope:     scope,
			ScopeSeq:  strconv.FormatUint(hub.scopeSeq[key], 10),
			Agent:     "system",
			SessionID: sessionID,
			Type:      "snapshot_required",
			TSMs:      time.Now().UnixMilli(),
			Payload:   map[string]any{"reason": snapshotReason},
		}
		raw, _ := json.Marshal(ev)
		initialFrames = append(initialFrames, formatSSEFrame(ev, raw))
	}
	hub.subs[sub.id] = sub
	hub.mu.Unlock()

	defer func() {
		hub.mu.Lock()
		delete(hub.subs, sub.id)
		hub.mu.Unlock()
		sub.terminate()
	}()

	w.Header().Set("Content-Type", "text/event-stream; charset=utf-8")
	w.Header().Set("Cache-Control", "no-cache, no-store")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")
	w.Header().Set("X-AW-Server-Time-Ms", strconv.FormatInt(time.Now().UnixMilli(), 10))
	w.WriteHeader(http.StatusOK)

	rc := http.NewResponseController(w)
	writeFrame := func(b []byte) error {
		_ = rc.SetWriteDeadline(time.Now().Add(frameWriteLimit))
		if _, err := w.Write(b); err != nil {
			return err
		}
		return rc.Flush()
	}

	// Send initial comment so headers flush immediately.
	if err := writeFrame([]byte(fmt.Sprintf(": keepalive %d\n\n", time.Now().UnixMilli()))); err != nil {
		return
	}
	for _, f := range initialFrames {
		if err := writeFrame(f); err != nil {
			return
		}
	}

	kaInterval := summaryKeepalive
	if scope == "focus" {
		kaInterval = focusKeepalive
	}
	ticker := time.NewTicker(kaInterval)
	defer ticker.Stop()

	ctx := r.Context()
	for {
		select {
		case <-ctx.Done():
			return
		case <-sub.closed:
			return
		case frame := <-sub.ch:
			if err := writeFrame(frame); err != nil {
				return
			}
		case <-ticker.C:
			ka := fmt.Sprintf(": keepalive %d\n\n", time.Now().UnixMilli())
			if err := writeFrame([]byte(ka)); err != nil {
				return
			}
		}
	}
}
