package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
	"unicode/utf8"
)

const sampleID = "01a26e90-0000-0000-0000-123456789abc"
const sendID = "11111111-2222-3333-4444-555555555555"

func fixture(t *testing.T, ag bool) (*Project, Log, Send) {
	t.Helper()
	root := t.TempDir()
	path := filepath.Join(root, "rollout-synthetic.jsonl")
	line := object{"type": "session_meta", "payload": object{"id": sampleID, "cwd": root}}
	if ag {
		path = filepath.Join(root, sampleID, ".system_generated", "logs", "transcript.jsonl")
		if e := os.MkdirAll(filepath.Dir(path), 0700); e != nil {
			t.Fatal(e)
		}
		line = object{"type": "USER_INPUT", "status": "DONE", "source": "USER_EXPLICIT", "content": "hi"}
	}
	b, _ := json.Marshal(line)
	if !ag {
		b = append(b, []byte("\n{\"type\":\"event_msg\",\"payload\":{\"type\":\"task_complete\"}}")...)
	}
	if e := os.WriteFile(path, append(b, '\n'), 0600); e != nil {
		t.Fatal(e)
	}
	p := &Project{Root: root, Logs: []string{path}, CodexMode: "workspace-write", AntigravityHook: ag, Artifacts: ag}
	if e := p.init(0); e != nil {
		t.Fatal(e)
	}
	l := p.logs[0]
	card := p.decorate(l, l.card())
	return p, l, Send{Text: "核对小屏", Action: "send", Rev: card["rev"].(string), Identity: card["identity"].(string), Nonce: sendID}
}

func TestQueueBoundaries(t *testing.T) {
	p, l, b := fixture(t, true)
	h := Host{projects: []*Project{p}}
	ev := Invocation{ConversationID: sampleID, TranscriptPath: l.path, WorkspacePaths: []string{p.Root}, HookEventName: "PreInvocation"}
	stale := b
	stale.Rev = "old"
	if p.follow(l, stale) == nil {
		t.Fatal("stale revision")
	}
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	if p.follow(l, b) == nil {
		t.Fatal("duplicate")
	}
	for _, mode := range []string{"root", "path", "event", "workspace", "mixed", "id"} {
		other := ev
		switch mode {
		case "root":
			other.RootConversationID = sendID
		case "path":
			other.TranscriptPath = filepath.Join(p.Root, "mismatch")
		case "event":
			other.HookEventName = "Stop"
		case "workspace":
			other.WorkspacePaths = []string{t.TempDir()}
		case "mixed":
			other.WorkspacePaths = []string{p.Root, t.TempDir()}
		case "id":
			other.ConversationID = sendID
		}
		if m, ack := h.delivery(other); len(m) != 0 || ack != nil {
			t.Fatal(mode)
		}
	}
	m, ack := h.delivery(ev)
	if ack == nil || m["injectSteps"].([]object)[0]["userMessage"] != b.Text {
		t.Fatal(m)
	}
	if _, dup := h.delivery(ev); dup != nil {
		t.Fatal("redelivery in flight")
	}
	ack(false)
	if p.work[l.key].State != "error" || p.work[l.key].Text != b.Text {
		t.Fatal("failed receipt")
	}
	b.Nonce = sampleID
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	old := b
	old.Action = "cancel"
	old.Nonce = sendID
	if p.follow(l, old) == nil {
		t.Fatal("old cancel affected new message")
	}
	_, ack = h.delivery(ev)
	ack(true)
	if _, ack = h.delivery(ev); ack != nil || p.work[l.key].State != "handed" {
		t.Fatal("duplicate handoff")
	}
	if p.follow(l, b) == nil {
		t.Fatal("replay")
	}
	b.Nonce = "22222222-3333-4444-5555-666666666666"
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	cancel := b
	cancel.Action = "cancel"
	if e := p.follow(l, cancel); e != nil {
		t.Fatal(e)
	}
	if _, ack = h.delivery(ev); ack != nil {
		t.Fatal("cancel")
	}
	b.Nonce = "33333333-4444-5555-6666-777777777777"
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	p.work[l.key].Created = time.Now().Add(-11 * time.Minute)
	if _, ack = h.delivery(ev); ack != nil {
		t.Fatal("expired")
	}
	p.decorate(l, l.card())
	if p.work[l.key].State != "expired" {
		t.Fatal("expiry not visible")
	}
	if e := os.WriteFile(filepath.Join(p.Root, sampleID, "task.md"), []byte("# tasks"), 0600); e != nil {
		t.Fatal(e)
	}
	if s, e := artifact(l, "task.md"); s != "# tasks" || e != nil {
		t.Fatal(s, e)
	}
	if _, e := artifact(l, "../task.md"); e == nil {
		t.Fatal("unlisted artifact")
	}
	cfg := filepath.Join(p.Root, "projects.json")
	raw, _ := json.Marshal([]*Project{p, p})
	if e := os.WriteFile(cfg, raw, 0600); e != nil {
		t.Fatal(e)
	}
	if _, e := readProjects(cfg); e == nil {
		t.Fatal("duplicate interactive log")
	}
}
func TestHookTransport(t *testing.T) {
	tmp := t.TempDir()
	t.Setenv("LocalAppData", tmp)
	t.Setenv("XDG_CACHE_HOME", tmp)
	p, l, b := fixture(t, true)
	h := Host{projects: []*Project{p}}
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	ln, e := h.hookServer()
	if e != nil {
		t.Fatal(e)
	}
	defer ln.Close()
	data, _ := json.Marshal(object{"hookEventName": "PreInvocation", "workspacePaths": []string{p.Root}, "transcriptPath": l.path, "conversationId": sampleID})
	var got bytes.Buffer
	hookInput(bytes.NewReader(data), &got)
	if got.String() != "{\"injectSteps\":[{\"userMessage\":\"核对小屏\"}]}\n" {
		t.Fatal(got.String())
	}
	got.Reset()
	hookInput(bytes.NewReader(data), &got)
	if got.String() != "{}\n" {
		t.Fatal("duplicated")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.work[l.key].State != "handed" {
		t.Fatal("receipt")
	}
}
func TestActiveAndFull(t *testing.T) {
	_, l, _ := fixture(t, false)
	f, e := os.OpenFile(l.path, os.O_WRONLY|os.O_APPEND, 0600)
	if e != nil {
		t.Fatal(e)
	}
	defer f.Close()
	put := func(typ, msg string) int64 {
		i, _ := f.Seek(0, io.SeekEnd)
		if e := json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": typ, "message": msg}}); e != nil {
			t.Fatal(e)
		}
		return i
	}
	put("task_started", "")
	if !l.active() {
		t.Fatal("active turn")
	}
	hidden := put("reasoning", "ignored")
	msg := strings.Repeat("长🌕", 4000)
	off := put("agent_message", msg)
	put("task_complete", "")
	if l.active() {
		t.Fatal("complete")
	}
	page, e := l.page(-1, 32)
	if e != nil || len(page.List) != 1 || !page.List[0].Long || !utf8.ValidString(page.List[0].Text) {
		t.Fatal("long preview")
	}
	if m, e := l.message(off); e != nil || m.Text != msg {
		t.Fatal("long read", e)
	}
	for _, x := range []int64{hidden, off + 1, -1} {
		if _, e := l.message(x); e == nil {
			t.Fatal("invalid offset exposed")
		}
	}
}

func TestCodexProtocol(t *testing.T) {
	for _, mode := range []string{"approve", "resolve", "stop", "active", "wrongPath", "wrongRoot", "network", "wrongScope", "readOnly", "ultra", "badSpeed", "auto", "strict", "readDowngrade", "stalePolicy"} {
		t.Run(mode, func(t *testing.T) {
			p, l, b := fixture(t, false)
			target := p.targets[l.key]
			switch mode {
			case "ultra", "badSpeed":
				b.Codex = &Controls{Model: "gpt-6.3-astra", Effort: "ultra", Speed: "priority"}
				if mode == "badSpeed" {
					b.Codex.Speed = "ultrafast"
				}
			case "strict", "stalePolicy":
				b.Codex = &Controls{Approval: "strict"}
			case "auto":
				p.CodexAutoReview = true
				b.Codex = &Controls{Approval: "auto"}
			case "readDowngrade":
				b.Codex = &Controls{Approval: "read"}
			}
			if mode == "readOnly" {
				target.Scope = "read-only"
				p.targets[l.key] = target
			}
			w := &Work{Nonce: b.Nonce, State: "running", Created: time.Now(), Stop: make(chan struct{}, 1)}
			p.work[l.key] = w
			local, remote := net.Pipe()
			defer local.Close()
			defer remote.Close()
			remote.SetDeadline(time.Now().Add(4 * time.Second))
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			result := make(chan error, 1)
			go func() { result <- talk(ctx, local, local, p, l, target, b, w) }()
			dec := json.NewDecoder(bufio.NewReader(remote))
			enc := json.NewEncoder(remote)
			get := func(method string) object {
				t.Helper()
				var a object
				if e := dec.Decode(&a); e != nil || method != "" && a["method"] != method {
					t.Fatal(method, a, e)
				}
				return a
			}
			put := func(a object) {
				t.Helper()
				if e := enc.Encode(a); e != nil {
					t.Fatal(e)
				}
			}
			reply := func(id int, x object) { put(object{"id": id, "result": x}) }
			reject := func() {
				t.Helper()
				if e := <-result; e == nil || strings.Contains(e.Error(), "中断") {
					t.Fatal(mode, e)
				}
			}
			get("initialize")
			reply(1, object{})
			if len(get("initialized")) != 1 {
				t.Fatal("initialized")
			}
			if params := get("thread/list")["params"].(map[string]any); params["currentAccountOnly"] != true || params["includedThreadIds"].([]any)[0] != target.ID {
				t.Fatal(params)
			}
			thread := object{"modelProvider": "provider", "id": target.ID, "cwd": p.Root, "path": l.path, "status": object{"type": "notLoaded"}}
			if mode == "active" {
				thread["status"] = object{"type": "active"}
			}
			if mode == "wrongPath" {
				thread["path"] = p.Root
			}
			reply(2, object{"data": []object{thread}})
			if mode == "active" || mode == "wrongPath" {
				reject()
				return
			}
			get("thread/read")
			reply(3, object{"thread": thread})
			if mode == "ultra" || mode == "badSpeed" {
				if req := get("model/list")["params"].(object); req["modelProvider"] != "provider" || req["includeHidden"] != false {
					t.Fatal(req)
				}
				reply(30, object{"data": []object{}, "nextCursor": "second"})
				if req := get("model/list")["params"].(object); req["cursor"] != "second" {
					t.Fatal(req)
				}
				reply(31, object{"data": []object{{"model": "gpt-6.3-astra", "supportedReasoningEfforts": []object{{"reasoningEffort": "ultra"}}, "serviceTiers": []object{{"id": "priority", "name": "Fast"}}}}})
				if mode == "badSpeed" {
					reject()
					return
				}
			}
			scope, approvalPolicy, reviewer := target.Scope, "on-request", "user"
			if mode == "readDowngrade" {
				scope = "read-only"
			}
			if mode == "strict" || mode == "stalePolicy" {
				approvalPolicy = "untrusted"
			}
			if mode == "auto" {
				reviewer = "auto_review"
			}
			if req := get("thread/resume")["params"].(map[string]any); req["excludeTurns"] != true || req["sandbox"] != scope || req["approvalPolicy"] != approvalPolicy || req["approvalsReviewer"] != reviewer {
				t.Fatal(req)
			}
			typ := "workspaceWrite"
			if mode == "wrongScope" || scope == "read-only" {
				typ = "readOnly"
			}
			policy := object{"type": typ, "networkAccess": mode == "network"}
			if mode == "wrongRoot" {
				policy["writableRoots"] = []string{t.TempDir()}
			}
			if mode == "stalePolicy" {
				approvalPolicy = "on-request"
			}
			reply(4, object{"thread": thread, "modelProvider": "provider", "cwd": p.Root, "approvalPolicy": approvalPolicy, "approvalsReviewer": reviewer, "sandbox": policy})
			if mode == "network" || mode == "wrongRoot" || mode == "wrongScope" || mode == "stalePolicy" {
				reject()
				return
			}
			start := get("turn/start")["params"].(object)
			if mode == "ultra" {
				if start["effort"] != "ultra" || start["model"] != "gpt-6.3-astra" || start["serviceTierForTurn"] != "priority" || start["serviceTier"] != nil {
					t.Fatal(start)
				}
			} else if start["effort"] != nil || start["model"] != nil || start["serviceTierForTurn"] != nil {
				t.Fatal("overrode defaults", start)
			}
			reply(5, object{"turn": object{"id": "current"}})
			put(object{"method": "turn/plan/updated", "params": object{"threadId": target.ID, "turnId": "current", "plan": []object{{"step": "核对排版", "status": "inProgress"}}}})
			wait := func(state string) string {
				t.Helper()
				for i := 0; i < 300; i++ {
					p.mu.Lock()
					got, req, plan := w.State, w.Request, w.Plan
					p.mu.Unlock()
					if got == state && strings.Contains(plan, "核对排版") {
						return req
					}
					time.Sleep(2 * time.Millisecond)
				}
				t.Fatal("wait for", state)
				return ""
			}
			wait("running")
			status := "completed"
			if mode == "stop" {
				b.Action = "stop"
				if e := p.follow(l, b); e != nil {
					t.Fatal(e)
				}
				get("turn/interrupt")
				status = "interrupted"
			} else {
				approval := func(kind string, id int) {
					put(object{"id": id, "method": "item/commandExecution/requestApproval", "params": object{"kind": kind, "command": "go test .", "cwd": p.Root, "threadId": target.ID, "turnId": "current"}})
				}
				decision := func(want string) {
					res := get("")["result"].(map[string]any)
					if res["decision"] != want {
						t.Fatal(res)
					}
				}
				approval("writeStdin", 71)
				decision("decline")
				approval("command", 72)
				if scope == "read-only" || mode == "auto" {
					decision("decline")
				} else {
					req := wait("approval")
					b.Action = "accept"
					b.Request = "stale"
					if p.follow(l, b) == nil {
						t.Fatal("stale")
					}
					b.Request = req
					if mode == "approve" {
						if e := p.follow(l, b); e != nil {
							t.Fatal(e)
						}
						decision("accept")
					} else {
						put(object{"method": "serverRequest/resolved", "params": object{"threadId": target.ID, "requestId": 72}})
						wait("running")
					}
					if p.follow(l, b) == nil {
						t.Fatal("duplicate")
					}
				}
			}
			put(object{"method": "turn/completed", "params": object{"threadId": target.ID, "turn": object{"id": "other", "status": "failed"}}})
			put(object{"method": "turn/completed", "params": object{"threadId": target.ID, "turn": object{"id": "current", "status": status}}})
			e := <-result
			if mode == "stop" && !errors.Is(e, stopped) || mode != "stop" && e != nil {
				t.Fatal(fmt.Sprint(mode, e))
			}
		})
	}
}

func TestBoundLink(t *testing.T) {
	p, l, _ := fixture(t, true)
	if !officialLink("Antigravity", "https://antigravity.google.com/example") || officialLink("Codex", "https://antigravity.google.com/example") || officialLink("Codex", "https://chatgpt.com/example?private=123") {
		t.Fatal("invalid provider link")
	}
	p.SessionLinks = map[string]string{sampleID: "https://antigravity.google.com/example"}
	if p.decorate(l, l.card())["sessionLink"] != p.SessionLinks[sampleID] {
		t.Fatal("missing bound link")
	}
}
