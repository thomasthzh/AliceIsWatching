package main

import (
	"bytes"
	"encoding/json"
	"github.com/klauspost/compress/zstd"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDSHRecords(t *testing.T) {
	for _, ext := range []string{".jsonl", ".jsonl.zstd"} {
		t.Run(ext, func(t *testing.T) {
			root := t.TempDir()
			path := filepath.Join(root, "session.v4"+ext)
			var log bytes.Buffer
			var encoder *zstd.Encoder
			if ext != ".jsonl" {
				encoder, _ = zstd.NewWriter(nil, zstd.WithEncoderConcurrency(1))
				defer encoder.Close()
			}
			add := func(obj object) {
				data, err := json.Marshal(obj)
				if err != nil {
					t.Fatal(err)
				}
				data = append(data, '\n')
				if encoder != nil {
					data = encoder.EncodeAll(data, nil)
				}
				log.Write(data)
			}
			add(object{"type": "session", "version": 4})
			parts := func(x string) []object { return []object{{"type": "text", "text": x}} }
			add(object{"type": "user/message", "time": 1700000000000, "data": object{"role": "user", "source": object{"kind": "user"}, "content": parts("检查阅读器")}})
			add(object{"type": "user/message", "data": object{"role": "user", "source": object{"kind": "injected-context"}, "content": parts("hidden")}})
			add(object{"type": "assistant/message", "data": object{"message": object{"role": "assistant", "source": object{"kind": "model", "model": "deepseek"}, "content": []object{{"type": "tool-call", "name": "read_file", "arguments": "hidden"}}}}})
			add(object{"type": "tool/result", "data": object{"message": object{"role": "tool", "content": parts("hidden")}}})
			reply := func(s string) {
				add(object{"type": "assistant/message", "data": object{"message": object{"role": "assistant", "source": object{"kind": "model", "model": "deepseek"}, "content": []object{{"type": "reasoning", "text": "hidden"}, {"type": "text", "text": s}}}}})
			}
			reply(strings.Repeat("正文", 3100))
			save := func() {
				if e := os.WriteFile(path, log.Bytes(), 0600); e != nil {
					t.Fatal(e)
				}
			}
			save()
			p := Project{Root: root, Logs: []string{path}, CodexMode: "workspace-write", AntigravityHook: true}
			if e := p.init(0); e != nil {
				t.Fatal(e)
			}
			l := p.logs[0]
			if l.agent != "DSH Go" || p.targets[l.key].Kind != "open" {
				t.Fatal("wrong provider")
			}
			first, e := l.page(-1, 2)
			if e != nil || !first.More || len(first.List) != 2 || first.List[0].Role != "activity" || first.List[0].Text != "read_file" || !first.List[1].Long {
				t.Fatal("page", e)
			}
			full, e := l.message(first.List[1].ID)
			if e != nil || full.Text != strings.Repeat("正文", 3100) {
				t.Fatal("long text", e)
			}
			before, e := l.page(first.Before, 2)
			if e != nil || len(before.List) != 1 || before.List[0].Text != "检查阅读器" {
				t.Fatal("before", e)
			}
			reply("完成")
			save()
			info := p.decorate(l, l.card())
			if info["model"] != "deepseek" || info["hint"] != "完成" {
				t.Fatal(info)
			}
			all, _ := l.page(-1, 32)
			raw, _ := json.Marshal(all)
			if len(all.List) != 4 || strings.Contains(string(raw), "hidden") {
				t.Fatal("unexpected data")
			}
		})
	}
}
func TestModelLabels(t *testing.T) {
	_, l, _ := fixture(t, false)
	f, _ := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	json.NewEncoder(f).Encode(object{"type": "turn_context", "payload": object{"model": "codex-model", "effort": "high", "instructions": "hidden"}})
	f.Close()
	c := l.card()
	b, _ := json.Marshal(c)
	if c["model"] != "codex-model" || c["effort"] != "high" || strings.Contains(string(b), "hidden") {
		t.Fatal(c)
	}
}
