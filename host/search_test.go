package main

import (
	"context"
	"encoding/json"
	"os"
	"strings"
	"testing"
)

func TestSearchWindow(t *testing.T) {
	sample := fake(t, 30000)
	p := &Project{Root: t.TempDir(), Logs: []string{sample.path}}
	if e := p.init(0); e != nil {
		t.Fatal(e)
	}
	l := p.logs[0]
	f, _ := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	for i := 0; i < 17; i++ {
		json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": "agent_message", "message": strings.Repeat("远", 5000) + "测试.[A] 🌍"}})
	}
	json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": "reasoning", "message": "测试.[A] 🌍"}})
	f.Close()
	ag, al, _ := fixture(t, true)
	h := Host{projects: []*Project{p, ag}}
	find := func(q, agent string) []object {
		var hits []object
		b := SearchRequest{Query: q, Agent: agent}
		for i := 0; i < 24; i++ {
			result, e := h.search(context.Background(), b)
			if e != nil {
				t.Fatal(e)
			}
			hits = append(hits, result["hits"].([]object)...)
			if !result["more"].(bool) {
				return hits
			}
			b.Slot = result["slot"].(int)
			b.Before = result["before"].(int64)
			b.Identity = result["identity"].(string)
		}
		t.Fatal("cursor stalled")
		return nil
	}
	if hits := find("M1 折光", ""); len(hits) != 1 {
		t.Fatal("early match", len(hits))
	}
	if hits := find("hi", "Antigravity"); len(hits) != 1 || hits[0]["identity"] != ag.identity(al) {
		t.Fatal("wrong agent")
	}
	if hits := find("hi", "Codex"); len(hits) != 0 {
		t.Fatal("wrong filter")
	}
	hits := find("测试.[a] 🌍", "")
	if len(hits) != 17 {
		t.Fatal("missing, duplicate, or hidden result", len(hits))
	}
	seen := map[int64]bool{}
	for _, v := range hits {
		off := v["offset"].(int64)
		if seen[off] || v["deep"] != true || v["identity"] != p.identity(l) {
			t.Fatal("bad hit")
		}
		if _, e := l.forward(off, v["mark"].(string)); e != nil {
			t.Fatal(e)
		}
		seen[off] = true
	}
	if _, err := h.search(context.Background(), SearchRequest{Query: "q", Before: 1, Identity: "wrong"}); err == nil {
		t.Fatal("unbound cursor")
	}
}
