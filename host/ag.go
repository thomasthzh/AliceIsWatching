package main

import (
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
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
			defer p.mu.Unlock()
			p.lastHook[l.key] = time.Now()
			w := p.work[l.key]
			if w == nil || w.State != "pending" || time.Since(w.Created) > 10*time.Minute {
				return object{}, nil
			}
			w.State = "delivering"
			w.Note = "正在交给本机 Hook"
			return object{"injectSteps": []object{{"userMessage": w.Text}}}, func(ok bool) {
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
	return object{}, nil
}
func (h *Host) hookServer() (net.Listener, error) {
	path := localSocket()
	if path == "" {
		return nil, errors.New("no socket directory")
	}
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
