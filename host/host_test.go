package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func fake(t *testing.T, count int) Log {
	t.Helper()
	p := filepath.Join(t.TempDir(), "rollout-1.jsonl")
	f, e := os.Create(p)
	if e != nil {
		t.Fatal(e)
	}
	w := bufio.NewWriterSize(f, 256<<10)
	for i := 0; i < count; i++ {
		role := "agent_message"
		if i%2 == 0 {
			role = "user_message"
		}
		fmt.Fprintf(w, "{\"timestamp\":\"2026-11-04T10:04:00Z\",\"type\":\"event_msg\",\"payload\":{\"type\":%q,\"message\":\"M%d 折光 🌙 %s\"}}\n", role, i, strings.Repeat("测试样本", 25))
	}
	w.Flush()
	f.Close()
	return openLog(p, "0-0")
}
func TestArchive(t *testing.T) {
	l := fake(t, 30000)
	fi, _ := os.Stat(l.path)
	for _, n := range []int{32, 64, 96} {
		var last int64 = -1
		count := 30000
		for j := 0; j < 2; j++ {
			p, e := l.page(last, n)
			if e != nil || len(p.List) != n || !p.More {
				t.Fatal(e, len(p.List))
			}
			for a := len(p.List) - 1; a >= 0; a-- {
				count--
				if !strings.HasPrefix(p.List[a].Text, fmt.Sprintf("M%d ", count)) {
					t.Fatal("out of order", p.List[a].Text, count)
				}
			}
			last = p.Before
		}
	}
	var out []byte
	t0 := time.Now()
	for i := 0; i < 500; i++ {
		p, err := l.page(-1, 32)
		if err != nil || len(p.List) != 32 {
			t.Fatal("unexpected page", err)
		}
		out, _ = json.Marshal(p)
	}
	t.Logf("synthetic 30000 rows; source=%d bytes; last 32 -> %d bytes; mean over 500 warm reads + encodes=%v", fi.Size(), len(out), time.Since(t0)/500)
}
func TestPageBoundaries(t *testing.T) {
	l := fake(t, 73)
	var before int64 = -1
	seen := map[int64]bool{}
	for i := 0; i < 3; i++ {
		a, e := l.page(before, 32)
		if e != nil {
			t.Fatal(e)
		}
		for _, v := range a.List {
			if seen[v.ID] {
				t.Fatal("dup")
			}
			seen[v.ID] = true
		}
		before = a.Before
		if i == 0 {
			f, _ := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
			fmt.Fprintln(f, `{"type":"event_msg","payload":{"type":"agent_message","message":"new"}}`)
			f.Close()
		}
		if i == 2 && a.More {
			t.Fatal("phantom page")
		}
	}
	if len(seen) != 73 {
		t.Fatal(len(seen))
	}
	a, _ := l.page(-1, 32)
	if a.List[31].Text != "new" {
		t.Fatal("tail not live")
	}
}
func TestSkippedAndPartial(t *testing.T) {
	l := fake(t, 5)
	f, _ := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	fmt.Fprintln(f, `{"type":"response_item","payload":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"duplicate"}]}}`)
	fmt.Fprintln(f, strings.Repeat("x", 150000))
	fmt.Fprintln(f, `{"type":"event_msg","payload":{"type":"reasoning","message":"scratch"}}`)
	fmt.Fprint(f, `{"type":"event_msg","pay`)
	f.Close()
	p, e := l.page(-1, 32)
	if e != nil || len(p.List) != 5 {
		t.Fatal(e, len(p.List))
	}
}
func TestAntigravity(t *testing.T) {
	file := filepath.Join(t.TempDir(), "transcript.jsonl")
	d := `{"source":"USER_EXPLICIT","content":"<USER_REQUEST>你好 🌊</USER_REQUEST><ADDITIONAL_METADATA>private</ADDITIONAL_METADATA>","type":"USER_INPUT","status":"DONE"}
{"source":"MODEL","type":"PLANNER_RESPONSE","content":"完成","status":"DONE"}
{"source":"MODEL","type":"PLANNER_RESPONSE","content":"未完成","status":"RUNNING"}
{"type":"TOOL","content":"internal"}
`
	os.WriteFile(file, []byte(d), 0600)
	l := openLog(file, "0-1")
	p, e := l.page(-1, 32)
	if e != nil || len(p.List) != 2 || p.List[0].Text != "你好 🌊" || p.List[1].Text != "完成" {
		t.Fatal(e, p)
	}
}
func TestResponseOnly(t *testing.T) {
	path := filepath.Join(t.TempDir(), "rollout-2.jsonl")
	a := `{"type":"response_item","payload":{"type":"message","role":"user","content":[{"type":"input_text","text":"hello"}]}}`
	os.WriteFile(path, []byte(a), 0600)
	p, e := openLog(path, "0").page(-1, 32)
	if e != nil || len(p.List) != 1 || p.List[0].Text != "hello" {
		t.Fatal(p, e)
	}
}
func TestGateway(t *testing.T) {
	l := fake(t, 20)
	p := &Project{Root: filepath.Dir(l.path), Logs: []string{l.path}}
	if e := p.init(0); e != nil {
		t.Fatal(e)
	}
	h := &Host{projects: []*Project{p}}
	pin := h.rotate()
	s := httptest.NewTLSServer(h)
	defer s.Close()
	send := func(method, path, token, tag, d string, status int) (string, string) {
		t.Helper()
		r, _ := http.NewRequest(method, s.URL+"/v1/"+path, bytes.NewBufferString(d))
		if token != "" {
			r.Header.Set("Authorization", "Bearer "+token)
		}
		if tag != "" {
			r.Header.Set("If-None-Match", tag)
		}
		res, e := s.Client().Do(r)
		if e != nil {
			t.Fatal(e)
		}
		defer res.Body.Close()
		b, _ := io.ReadAll(res.Body)
		if res.StatusCode != status {
			t.Fatalf("%s expected %d got %d: %s", path, status, res.StatusCode, b)
		}
		return string(b), res.Header.Get("ETag")
	}
	send("GET", "home", "", "", "", 401)
	// P0-01: /v1/pair is permanently disabled (410 Gone); legacy tokens are read-only fallback only.
	send("POST", "pair", "", "", "{}", 410)
	k := fmt.Sprintf(`{"code":%q}`, pin)
	send("POST", "pair", "", "", k, 410)
	legacyToken := h.pair(pin)
	if legacyToken == "" {
		t.Fatal("failed to mint legacy read-only test token")
	}
	b, tag := send("GET", "home", legacyToken, "", "", 200)
	if !strings.Contains(b, "Codex") || strings.Contains(b, l.path) {
		t.Fatal("metadata")
	}
	send("GET", "home", legacyToken, tag, "", 304)
	first, _ := send("GET", "page?key=0-0", legacyToken, "", "", 200)
	var page Page
	if json.Unmarshal([]byte(first), &page) != nil || len(page.List) != 20 {
		t.Fatal("bad page")
	}
	after := page.List[19].ID
	f, e := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		t.Fatal(e)
	}
	fmt.Fprintln(f, `{"type":"event_msg","payload":{"type":"agent_message","message":"new"}}`)
	f.Close()
	send("GET", "home", legacyToken, tag, "", 200)
	delta, _ := send("GET", fmt.Sprintf("page?key=0-0&after=%d", after), legacyToken, "", "", 200)
	if json.Unmarshal([]byte(delta), &page) != nil || !page.Delta || len(page.List) != 1 || page.List[0].Text != "new" {
		t.Fatal("delta", delta)
	}
	send("GET", "page?key=9-0", legacyToken, "", "", 404)
	// P0-01: Legacy v1 tokens cannot execute mutating routes (403 v1_readonly).
	send("POST", "ask?key=0", legacyToken, "", `{"text":"fixture"}`, 403)
	h.rotate()
	send("GET", "home", legacyToken, "", "", 401)
}
func TestFiles(t *testing.T) {
	dir := t.TempDir()
	p := Project{Root: dir}
	if e := p.init(0); e != nil {
		t.Fatal(e)
	}
	git := func(args ...string) {
		cmd := exec.Command("git", args...)
		cmd.Dir = dir
		if b, e := cmd.CombinedOutput(); e != nil {
			t.Fatal(string(b))
		}
	}
	git("init", "--quiet")
	for _, n := range []string{"readme.txt", ".env", "secret.txt"} {
		os.WriteFile(filepath.Join(dir, n), []byte("first\n"), 0600)
	}
	git("add", "--", "readme.txt", ".env", "secret.txt")
	os.WriteFile(filepath.Join(dir, "readme.txt"), []byte("second\n"), 0600)
	list, e := p.files()
	if e != nil || len(list) != 1 || list[0].Code == "" {
		t.Fatal(list, e)
	}
	snapshot, e := p.changes()
	if e != nil || snapshot["staged"].(object)["plus"] != 1 || snapshot["unstaged"].(object)["minus"] != 1 {
		t.Fatal("diff view", snapshot, e)
	}
	s, e := p.readFile("readme.txt", false)
	if e != nil || s != "second\n" {
		t.Fatal(e, s)
	}
	s, e = p.readFile("readme.txt", true)
	if e != nil || !strings.Contains(s, "+second") || !strings.Contains(s, "+first") {
		t.Fatal(e, s)
	}
	for _, name := range []string{".env", "secret.txt", "../readme.txt", "C:/", "x\\b", ".git/config", "not-tracked"} {
		if _, e = p.readFile(name, false); e == nil {
			t.Fatal("expected blocked file")
		}
	}
}
