package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func endpoint(t *testing.T, h *Host, path string, want int) map[string]any {
	t.Helper()
	req := httptest.NewRequest("GET", "/v1/"+path, nil)
	req.Header.Set("Authorization", "Bearer "+h.token)
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req)
	if w.Code != want {
		t.Fatalf("%s: %d / %d", path, w.Code, want)
	}
	var obj map[string]any
	if err := json.Unmarshal(w.Body.Bytes(), &obj); err != nil {
		t.Fatal(err)
	}
	return obj
}
func TestReadAnchorAndHandoff(t *testing.T) {
	sample := fake(t, 30000)
	p := &Project{Root: t.TempDir(), Logs: []string{sample.path}}
	if e := p.init(0); e != nil {
		t.Fatal(e)
	}
	l := p.logs[0]
	h := Host{projects: []*Project{p}}
	h.pair(h.rotate())
	tail, _ := l.page(-1, 32)
	old := tail.List[6]
	f, e := os.OpenFile(l.path, os.O_WRONLY|os.O_APPEND, 0600)
	if e != nil {
		t.Fatal(e)
	}
	for i := 30000; i < 30440; i++ {
		fmt.Fprintf(f, "{\"type\":\"event_msg\",\"payload\":{\"type\":\"user_message\",\"message\":\"M%d\"}}\n", i)
	}
	f.Close()
	if !l.valid() {
		t.Fatal("append invalidated binding")
	}
	win, e := l.forward(old.ID, old.Mark)
	if e != nil || !win.Later || !win.More || len(win.List) != 32 || win.List[0].Text != old.Text {
		t.Fatal("cannot reopen historical row", e)
	}
	n := 29974
	for {
		for i, m := range win.List {
			if !strings.HasPrefix(m.Text, fmt.Sprintf("M%d", n+i)) {
				t.Fatal("gap in forward traversal", n+i, m.Text)
			}
		}
		n += len(win.List)
		if !win.Later {
			break
		}
		last := win.List[len(win.List)-1]
		win, e = l.forward(last.ID, last.Mark)
		n--
		if e != nil || len(win.List) < 2 {
			t.Fatal("stalled")
		}
	}
	if n != 30440 {
		t.Fatal(n)
	}
	if _, e := l.forward(old.ID+1, old.Mark); e == nil {
		t.Fatal("mid-row offset")
	}
	if _, e := l.forward(old.ID, "different"); e == nil {
		t.Fatal("stale proof")
	}
	if e := h.handoff([]string{"1", "2"}); e != nil {
		t.Fatal(e)
	}
	if h.mark.Summary != "M30438" {
		t.Fatal(h.mark.Summary)
	}
	path := fmt.Sprintf("page?key=0-0&at=%d&mark=%s&identity=", h.mark.Offset, h.mark.Mark)
	endpoint(t, &h, path+"other", 409)
	if pg := endpoint(t, &h, path+h.mark.Identity, 200); len(pg["list"].([]any)) != 2 {
		t.Fatal("wrong handoff window")
	}
	if !bytes.Contains(h.home(), []byte("M30438")) {
		t.Fatal("handoff missing")
	}
	h.mark.Created = time.Now().Add(-16 * time.Minute).UnixMilli()
	if !bytes.Contains(h.home(), []byte("\"handoff\":null")) {
		t.Fatal("handoff not expired")
	}
	if e := h.handoff([]string{"0"}); e != nil || h.mark != nil {
		t.Fatal("clear")
	}
}
func TestGuardReplacementAndDelta(t *testing.T) {
	p, l, _ := fixture(t, false)
	add := func(name string) {
		f, e := os.OpenFile(l.path, os.O_WRONLY|os.O_APPEND, 0600)
		if e != nil {
			t.Fatal(e)
		}
		json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": "agent_message", "message": name}})
		f.Close()
	}
	add("AAAA")
	h := Host{projects: []*Project{p}}
	h.pair(h.rotate())
	page, _ := l.page(-1, 32)
	m := page.List[0]
	b, _ := os.ReadFile(l.path)
	b = bytes.Replace(b, []byte("AAAA"), []byte("BBBB"), 1)
	if e := os.WriteFile(l.path, b, 0600); e != nil {
		t.Fatal(e)
	}
	add("CCCC")
	q := fmt.Sprintf("key=0-0&identity=%s&mark=%s", p.identity(l), m.Mark)
	result := endpoint(t, &h, "page?"+q+fmt.Sprintf("&after=%d", m.ID), 200)
	if result["delta"] == true || len(result["list"].([]any)) != 2 {
		t.Fatal("mixed old/new records")
	}
	endpoint(t, &h, "message?"+q+fmt.Sprintf("&id=%d", m.ID), 409)
	b = bytes.Replace(b, []byte(sampleID), []byte(sendID), 1)
	if e := os.WriteFile(l.path, b, 0600); e != nil {
		t.Fatal(e)
	}
	if l.valid() {
		t.Fatal("wrong identity")
	}
	endpoint(t, &h, "page?"+q, 409)
	if !bytes.Contains(h.home(), []byte("\"invalid\":true")) {
		t.Fatal("not quarantined")
	}
}
func TestReceiptsAndDesktopStatus(t *testing.T) {
	p, l, b := fixture(t, true)
	h := Host{projects: []*Project{p}}
	h.pair(h.rotate())
	if e := p.follow(l, b); e != nil {
		t.Fatal(e)
	}
	cancel := b
	cancel.Action = "cancel"
	if e := p.follow(l, cancel); e != nil {
		t.Fatal(e)
	}
	other := b
	other.Nonce = sampleID
	if e := p.follow(l, other); e != nil {
		t.Fatal(e)
	}
	cancel.Nonce = sampleID
	if e := p.follow(l, cancel); e != nil {
		t.Fatal(e)
	}
	if p.follow(l, b) == nil {
		t.Fatal("old replay was accepted")
	}
	q := "receipt?key=0-0&nonce=" + b.Nonce + "&identity="
	endpoint(t, &h, q+"wrong", 409)
	receipt := endpoint(t, &h, q+b.Identity, 200)
	if receipt["accepted"] != true || receipt["nonce"] != b.Nonce {
		t.Fatal(receipt)
	}
	if p.receipt(Log{key: "different"}, b.Nonce)["accepted"] == true {
		t.Fatal("receipt scope")
	}
	_, c, _ := fixture(t, false)
	f, _ := os.OpenFile(c.path, os.O_APPEND|os.O_WRONLY, 0600)
	json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": "task_started"}})
	if c.card()["turn"] != "open" {
		t.Fatal("missing open state")
	}
	json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": "turn_aborted"}})
	f.Close()
	if c.card()["turn"] != "closed" {
		t.Fatal("missing closed state")
	}
}

func TestDenseLogsAndUnknownTurn(t *testing.T) {
	p, l, _ := fixture(t, false)
	f, err := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	if err != nil {
		t.Fatal(err)
	}
	emit := func(kind, body string) {
		if err := json.NewEncoder(f).Encode(object{"type": "event_msg", "payload": object{"type": kind, "message": body}}); err != nil {
			t.Fatal(err)
		}
	}
	emit("task_started", "")
	emit("user_message", "起点")
	pg, err := l.page(-1, 32)
	if err != nil || len(pg.List) != 1 {
		t.Fatal(err)
	}
	first := pg.List[0]
	emit("ignored", strings.Repeat("x", maxScan+200))
	emit("agent_message", "跨过大段工具记录")
	for i := 0; i < 310; i++ {
		emit("exec_command_end", "")
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}
	if l.turnStatus() != "unknown" || !l.active() {
		t.Fatal("unknown is not idle")
	}
	next, err := l.forward(first.ID, first.Mark)
	if err != nil || len(next.List) != 32 || next.List[1].Text != "跨过大段工具记录" || !next.Later {
		t.Fatal("forward stalled", err)
	}
	h := Host{projects: []*Project{p}}
	if err := h.handoff([]string{"1"}); err != nil || h.mark.Summary != "起点" {
		t.Fatal("lost last question", err)
	}
}

func TestSameRevisionCacheIsolation(t *testing.T) {
	p, l, _ := fixture(t, true)
	h := Host{projects: []*Project{p}}
	if err := h.handoff([]string{"1"}); err != nil {
		t.Fatal(err)
	}
	if !bytes.Contains(h.home(), []byte("\"summary\":\"hi\"")) {
		t.Fatal("expected handoff")
	}
	fi, _ := os.Stat(l.path)
	raw, _ := os.ReadFile(l.path)
	raw = bytes.Replace(raw, []byte("\"hi\""), []byte("\"by\""), 1)
	if err := os.WriteFile(l.path, raw, 0600); err != nil {
		t.Fatal(err)
	}
	if err := os.Chtimes(l.path, fi.ModTime(), fi.ModTime()); err != nil {
		t.Fatal(err)
	}
	after, _ := os.Stat(l.path)
	if revision(fi) != revision(after) {
		t.Fatal("fixture revision mismatch")
	}
	result := h.home()
	if !bytes.Contains(result, []byte("\"invalid\":true")) || !bytes.Contains(result, []byte("\"handoff\":null")) {
		t.Fatal("stale cache")
	}
	if _, err := l.page(-1, 32); err == nil {
		t.Fatal("read replaced log")
	}
}

func TestRebindAfterRestart(t *testing.T) {
	p, l, _ := fixture(t, true)
	again := openLog(l.path, l.key)
	if p.identity(l) != p.identity(again) {
		t.Fatal("lost original file across restart")
	}
	f, err := os.OpenFile(l.path, os.O_APPEND|os.O_WRONLY, 0600)
	if err != nil {
		t.Fatal(err)
	}
	fmt.Fprintln(f, "{}")
	f.Close()
	if p.identity(l) != p.identity(openLog(l.path, l.key)) {
		t.Fatal("append changed original file identity")
	}
	other := openLog(fake(t, 1).path, l.key)
	if l.origin.instance != "" && other.origin.instance == l.origin.instance {
		t.Fatal("different files share an instance")
	}
	// Isolate the instance component: same slot, path, prefix and provider ID.
	again.origin.instance = "different"
	if p.identity(l) == p.identity(again) {
		t.Fatal("would restore a draft into another file")
	}
}
