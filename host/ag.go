package main

import (
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// A private OS-local socket, never exposed via the HTTP/Serve interface.
// The project owner adds the documented PreInvocation extension in Antigravity.
type Invocation struct {
	HookEventName, ConversationID, TranscriptPath, RootConversationID string
	WorkspacePaths                                                    []string
}

func localSocket() string {
	dir, err := os.UserCacheDir()
	if err != nil {
		return ""
	}
	return filepath.Join(dir, "Prism-AG.sock")
}

// AGHookQueueItem is a persisted FIFO entry awaiting atomic PreInvocation claim (P0-06).
type AGHookQueueItem struct {
	CommandID      string `json:"commandId"`
	MachineID      string `json:"machineId"`
	DeviceID       string `json:"deviceId"`
	ConversationID string `json:"conversationId"`
	TranscriptPath string `json:"transcriptPath"`
	WorkspacePath  string `json:"workspacePath"`
	Text           string `json:"text"`
	CreatedAtMs    int64  `json:"createdAtMs"`
	ExpiresAtMs    int64  `json:"expiresAtMs"`
	Claimed        bool   `json:"claimed"`
}

// AGHookQueue persists Antigravity PreInvocation messages in FIFO order and claims
// them atomically, transitioning receipts to accepted/hook_claimed (NEVER executed).
type AGHookQueue struct {
	mu       sync.Mutex
	path     string
	items    []*AGHookQueueItem
	lastHook map[string]int64 // conversationId -> unix ms
	receipts *ReceiptStore
}

func LoadAGHookQueue(dataDir string, receipts *ReceiptStore) *AGHookQueue {
	q := &AGHookQueue{
		path:     filepath.Join(dataDir, "ag_hook_queue.json"),
		lastHook: map[string]int64{},
		receipts: receipts,
	}
	if raw, err := os.ReadFile(q.path); err == nil {
		var items []*AGHookQueueItem
		if json.Unmarshal(raw, &items) == nil {
			q.items = items
		}
	}
	return q
}

func (q *AGHookQueue) persistLocked() error {
	if q.path == "" {
		return nil
	}
	b, err := json.Marshal(q.items)
	if err != nil {
		return err
	}
	return writeFileAtomic(q.path, b, 0600)
}

func (q *AGHookQueue) Enqueue(item AGHookQueueItem) error {
	if q == nil {
		return errors.New("ag hook queue unavailable")
	}
	now := time.Now().UnixMilli()
	if item.CreatedAtMs == 0 {
		item.CreatedAtMs = now
	}
	if item.ExpiresAtMs == 0 {
		item.ExpiresAtMs = now + (10 * time.Minute).Milliseconds()
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	cp := item
	q.items = append(q.items, &cp)
	if len(q.items) > 256 {
		q.items = q.items[len(q.items)-256:]
	}
	return q.persistLocked()
}

func (q *AGHookQueue) Claim(ev Invocation) (object, receipt) {
	if q == nil || ev.HookEventName != "PreInvocation" || len(ev.WorkspacePaths) != 1 || !uuid.MatchString(ev.ConversationID) || (ev.RootConversationID != "" && ev.RootConversationID != ev.ConversationID) {
		return object{}, nil
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	now := time.Now().UnixMilli()
	q.lastHook[ev.ConversationID] = now
	for i, it := range q.items {
		if it.Claimed || now > it.ExpiresAtMs {
			continue
		}
		if it.ConversationID != ev.ConversationID {
			continue
		}
		if it.TranscriptPath != "" && !same(it.TranscriptPath, ev.TranscriptPath) {
			continue
		}
		if it.WorkspacePath != "" && !same(it.WorkspacePath, ev.WorkspacePaths[0]) {
			continue
		}
		it.Claimed = true
		_ = q.persistLocked()
		idx := i
		itemCopy := *it
		return object{"injectSteps": []object{{"userMessage": itemCopy.Text}}}, func(ok bool) {
			q.mu.Lock()
			if !ok && idx < len(q.items) && q.items[idx].CommandID == itemCopy.CommandID {
				q.items[idx].Claimed = false
				_ = q.persistLocked()
			}
			q.mu.Unlock()
			if q.receipts != nil {
				if ok {
					// P0-04: hook_claimed is accepted, NEVER executed!
					_, _ = q.receipts.Update(itemCopy.MachineID, itemCopy.DeviceID, itemCopy.CommandID, "accepted", "hook_claimed", "", "hook_"+itemCopy.CommandID, "", "")
				} else {
					_, _ = q.receipts.Update(itemCopy.MachineID, itemCopy.DeviceID, itemCopy.CommandID, "unknown", "none", "", "", "hook_ack_failed", "hook delivery acknowledgement lost")
				}
			}
		}
	}
	return object{}, nil
}

// HookState reports the independent hook badge state (separated from task.md, P0-06).
func (q *AGHookQueue) HookState(conversationID string) string {
	if q == nil || conversationID == "" {
		return "none"
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	now := time.Now().UnixMilli()
	hasPending := false
	for _, it := range q.items {
		if !it.Claimed && now <= it.ExpiresAtMs && it.ConversationID == conversationID {
			hasPending = true
			break
		}
	}
	if hasPending {
		return "pending"
	}
	if last, ok := q.lastHook[conversationID]; ok && now-last < (15*time.Minute).Milliseconds() {
		return "connected"
	}
	return "none"
}

// MergeAGHooksJSON safely generates or merges a PreInvocation entry into .agents/hooks.json
// without clobbering unrelated user hooks (read-only helper; never auto-writes live workspaces).
func MergeAGHooksJSON(existing []byte, hostExePath string) ([]byte, error) {
	if strings.TrimSpace(hostExePath) == "" {
		return nil, errors.New("host executable path required")
	}
	root := map[string]any{}
	if len(strings.TrimSpace(string(existing))) > 0 {
		if err := json.Unmarshal(existing, &root); err != nil {
			return nil, errors.New("existing hooks.json is not valid JSON")
		}
	}
	hooks, _ := root["hooks"].(map[string]any)
	if hooks == nil {
		hooks = map[string]any{}
	}
	pre, _ := hooks["PreInvocation"].([]any)
	entry := map[string]any{
		"name":    "alice-is-watching-v2",
		"command": hostExePath,
		"args":    []string{"--antigravity-hook"},
	}
	replaced := false
	for i, raw := range pre {
		if m, ok := raw.(map[string]any); ok && m["name"] == "alice-is-watching-v2" {
			pre[i] = entry
			replaced = true
			break
		}
	}
	if !replaced {
		pre = append(pre, entry)
	}
	hooks["PreInvocation"] = pre
	root["hooks"] = hooks
	return json.MarshalIndent(root, "", "  ")
}

type receipt func(bool)

func (h *Host) delivery(ev Invocation) (object, receipt) {
	if ev.HookEventName != "PreInvocation" || len(ev.WorkspacePaths) != 1 || !uuid.MatchString(ev.ConversationID) || (ev.RootConversationID != "" && ev.RootConversationID != ev.ConversationID) {
		return object{}, nil
	}
	for _, p := range h.projects {
		if !p.AntigravityHook || !same(p.Root, ev.WorkspacePaths[0]) {
			continue
		}
		for _, l := range p.logs {
			t := p.targets[l.key]
			if t.Kind != "queue" || t.ID != ev.ConversationID || !same(l.path, ev.TranscriptPath) || !l.valid() {
				continue
			}
			p.mu.Lock()
			p.lastHook[l.key] = time.Now()
			w := p.work[l.key]
			if w == nil || w.State != "pending" || time.Since(w.Created) > 10*time.Minute {
				p.mu.Unlock()
				break
			}
			w.State = "delivering"
			w.Note = "正在交给本机 Hook"
			text := w.Text
			p.mu.Unlock()
			return object{"injectSteps": []object{{"userMessage": text}}}, func(ok bool) {
				p.mu.Lock()
				defer p.mu.Unlock()
				if w.State != "delivering" {
					return
				}
				w.State = "error"
				w.Note = "交接结果未知，请先核对原会话"
				if ok {
					w.State = "handed"
					w.Note = "已交给 Hook，模型接收情况请看原会话"
					w.Text = ""
				}
			}
		}
	}
	if h.agQueue != nil {
		return h.agQueue.Claim(ev)
	}
	return object{}, nil
}
func (h *Host) hookServer() (net.Listener, error) {
	path := localSocket()
	if path == "" {
		return nil, errors.New("no socket directory")
	}
	_ = os.Remove(path)
	ln, e := net.Listen("unix", path)
	if e != nil {
		return nil, e
	}
	go func() {
		for {
			c, e := ln.Accept()
			if e != nil {
				return
			}
			c.SetDeadline(time.Now().Add(1500 * time.Millisecond))
			var ev Invocation
			if json.NewDecoder(io.LimitReader(c, 64<<10)).Decode(&ev) == nil {
				msg, done := h.delivery(ev)
				err := json.NewEncoder(c).Encode(msg)
				if done != nil {
					var ack struct{ Received bool }
					done(err == nil && json.NewDecoder(io.LimitReader(c, 128)).Decode(&ack) == nil && ack.Received)
				}
			}
			c.Close()
		}
	}()
	return ln, nil
}
func hookInput(r io.Reader, out io.Writer) {
	var ev Invocation
	if json.NewDecoder(io.LimitReader(r, 4<<20)).Decode(&ev) != nil || ev.HookEventName != "PreInvocation" {
		json.NewEncoder(out).Encode(object{})
		return
	}
	c, e := net.DialTimeout("unix", localSocket(), 500*time.Millisecond)
	if e != nil {
		json.NewEncoder(out).Encode(object{})
		return
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(1400 * time.Millisecond))
	if json.NewEncoder(c).Encode(ev) != nil {
		json.NewEncoder(out).Encode(object{})
		return
	}
	// Only pass text supplied by the paired human, never a command, configuration, or tool decision.
	var result struct {
		InjectSteps []struct{ UserMessage string }
	}
	if json.NewDecoder(io.LimitReader(c, 128<<10)).Decode(&result) != nil || len(result.InjectSteps) != 1 {
		json.NewEncoder(out).Encode(object{})
		return
	}
	if json.NewEncoder(out).Encode(object{"injectSteps": []object{{"userMessage": result.InjectSteps[0].UserMessage}}}) == nil {
		json.NewEncoder(c).Encode(object{"received": true})
	}
}
