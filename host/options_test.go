package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/klauspost/compress/zstd"
)

func TestSelectionBounds(t *testing.T) {
	p, l, _ := fixture(t, false)
	target := p.targets[l.key]
	for _, c := range []Controls{{Approval: "auto"}, {Approval: "not-an-approval"}, {Speed: "ultrafast"}, {Effort: "ultra"}} {
		if _, _, _, e := c.policy(p, target); e == nil {
			t.Fatal(c)
		}
	}
	target.Scope = "read-only"
	p.CodexAutoReview = true
	for _, kind := range []string{"auto", "strict", "workspace-write"} {
		if _, _, _, e := (Controls{Approval: kind}).policy(p, target); e == nil {
			t.Fatal(kind)
		}
	}
	var page ModelPage
	if json.Unmarshal([]byte(`{"data":[{"model":"hidden","hidden":true},{"model":"a","defaultReasoningEffort":"high","supportedReasoningEfforts":[{"reasoningEffort":"high"}],"serviceTiers":[{"id":"priority","name":"Fast"}]}]}`), &page) != nil {
		t.Fatal("fixture")
	}
	list := page.picks()
	if len(list) != 1 || list[0].Default != "high" || !(Controls{Model: "a", Effort: "high", Speed: "default"}).matches(list) {
		t.Fatal(list)
	}
	for _, c := range []Controls{{Model: "a", Speed: "fast"}, {Model: "hidden"}, {Model: "a", Effort: "ultra"}, {Model: "a", Speed: "ultrafast"}} {
		if c.matches(list) {
			t.Fatal(c)
		}
	}
	p, l, b := fixture(t, true)
	b.Codex = &Controls{Model: "a"}
	if p.follow(l, b) == nil {
		t.Fatal("non-Codex accepted controls")
	}
}
func TestDSHBoard(t *testing.T) {
	for _, ext := range []string{".jsonl", ".jsonl.zstd"} {
		t.Run(ext, func(t *testing.T) {
			dir := t.TempDir()
			f := filepath.Join(dir, "session.v4"+ext)
			text := `{"type":"session","version":4,"origin":"side"}
{"type":"session/title","data":{"title":"Check release"}}
{"type":"todo/write","data":{"todos":[{"status":"pending","content":"old-value"}]}}
{"type":"turn/start","data":{"turn":9}}
{"type":"user/message","data":{"role":"user","source":{"kind":"injected-context"},"content":[{"type":"text","text":"private-data"}]}}
{"type":"user/message","data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"test this"}]}}
{"type":"step/start","data":{"turn":9,"step":1}}
{"type":"assistant/message","data":{"turn":9,"usage":{"inputTokens":14,"outputTokens":8},"stream":["private-data"]}}
{"type":"tool/call","data":{"turn":9,"callId":"id","name":"edit","arguments":"private-data"}}
{"type":"tool/result","data":{"turn":9,"message":{"isError":true,"content":"private-data"}}}
{"type":"todo/write","data":{"todos":[{"status":"in_progress","content":"demo"},{"status":"completed","content":"one"}]}}
{"type":"deliverables/presented","data":{"turn":9,"files":[{"path":"C:/private-data/items/report.md","description":"report"},{"path":".env"}]}}
{"type":"turn/end","data":{"turn":9,"reason":{"kind":"blocked"}}}
{"type":"turn/start","data":{"turn":10}}
`
			save := func(s string) {
				b := []byte(s)
				if ext == ".jsonl.zstd" {
					enc, _ := zstd.NewWriter(nil, zstd.WithEncoderConcurrency(1))
					b = enc.EncodeAll(b, nil)
					enc.Close()
				}
				if e := os.WriteFile(f, b, 0600); e != nil {
					t.Fatal(e)
				}
			}
			save(text)
			l := openLog(f, "0")
			board, e := l.harness()
			if e != nil {
				t.Fatal(e)
			}
			buf, _ := json.Marshal(board)
			if strings.Contains(string(buf), "old-value") || strings.Contains(string(buf), "private-data") || strings.Contains(string(buf), ".env") {
				t.Fatal("non-display data")
			}
			if board["origin"] != "side" || board["title"] != "Check release" || len(board["todos"].([]object)) != 2 || len(board["files"].([]object)) != 1 {
				t.Fatal(string(buf))
			}
			turns := board["turns"].([]*turnSummary)
			if len(turns) != 2 || turns[1].Status != "" {
				t.Fatal(string(buf))
			}
			first := turns[0]
			if first.Steps != 1 || first.Calls != 1 || first.Errors != 1 || first.Status != "blocked" || first.Input != 14 || first.Output != 8 || !first.Metered {
				t.Fatal(first)
			}
			page, e := l.forward(first.Offset, first.Mark)
			if e != nil || page.List[0].Text != "test this" {
				t.Fatal("turn anchor", e)
			}
			save(text + `{"type":"todo/write","data":{"todos":[]}}` + "\n")
			l = openLog(f, "0")
			board, e = l.harness()
			if e != nil || len(board["todos"].([]object)) != 0 || board["hasTodos"] != true {
				t.Fatal("empty replacement", e)
			}
		})
	}
}
