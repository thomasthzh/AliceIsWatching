package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"github.com/klauspost/compress/zstd"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

const autoUUID = "12345678-1234-1234-1234-123456789abc"
const question = `{"type":"event_msg","payload":{"type":"user_message","message":"自动识别"}}` + "\n"
const answer = `{"type":"event_msg","payload":{"type":"agent_message","message":"新消息"}}` + "\n"
const agQuestion = `{"source":"USER_EXPLICIT","type":"USER_INPUT","content":"<USER_REQUEST>轨道</USER_REQUEST>","status":"DONE"}` + "\n"
const dsQuestion = `{"type":"user/message","data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"隔离会话"}]}}` + "\n"

func putLog(t *testing.T, path, body string) string {
	t.Helper()
	if e := os.MkdirAll(filepath.Dir(path), 0700); e != nil {
		t.Fatal(e)
	}
	if e := os.WriteFile(path, []byte(body), 0600); e != nil {
		t.Fatal(e)
	}
	return path
}
func isolated(t *testing.T) locations {
	t.Helper()
	base := t.TempDir()
	t.Setenv("HOME", base)
	t.Setenv("USERPROFILE", base)
	t.Setenv("LOCALAPPDATA", base)
	t.Setenv("CODEX_HOME", filepath.Join(base, "custom-codex"))
	t.Setenv("DSH_HOME", filepath.Join(base, "custom-dsh"))
	loc := localRoots()
	if loc.home != base {
		t.Fatal("expected isolated home")
	}
	return loc
}
func TestLocalRootsAndIncrementalRead(t *testing.T) {
	loc := isolated(t)
	h := Host{lib: newLibrary()}
	h.lib.scan(loc, nil)
	if len(h.allProjects()) > 0 || h.lib.current.Load().loading {
		t.Fatal("empty home")
	}
	cwd := filepath.Join(loc.home, "same project")
	meta, _ := json.Marshal(object{"type": "session_meta", "payload": object{"id": autoUUID, "cwd": cwd}})
	codex := putLog(t, filepath.Join(loc.codex[1], "sessions", "2026", "12", "14", "rollout-1.jsonl"), string(meta)+"\n"+question)
	putLog(t, filepath.Join(loc.codex[0], "archived_sessions", "rollout-archived.jsonl"), question)
	putLog(t, filepath.Join(loc.codex[0], "sessions", "rollout-custom.jsonl"), question)
	putLog(t, filepath.Join(loc.codex[1], "sessions", "random.jsonl"), question)
	putLog(t, filepath.Join(loc.codex[1], "sessions", "other", "rollout-hidden.jsonl"), question)
	putLog(t, filepath.Join(loc.home, "unrelated", "rollout-outside.jsonl"), question)
	if err := os.Symlink(codex, filepath.Join(loc.codex[1], "sessions", "rollout-linked.jsonl")); err != nil {
		t.Log("symlink creation unavailable")
	}
	if err := os.Symlink(filepath.Join(loc.home, "unrelated"), filepath.Join(loc.codex[1], "sessions", "2025")); err != nil {
		t.Log("directory link creation unavailable")
	}
	var brain string
	for _, app := range []string{"antigravity", "antigravity-ide", "antigravity-cli"} {
		brain = filepath.Join(loc.gemini, app, "brain", autoUUID)
		for _, name := range []string{"transcript.jsonl", "transcript_full.jsonl"} {
			putLog(t, filepath.Join(brain, ".system_generated", "logs", name), agQuestion)
		}
	}
	dsMeta, _ := json.Marshal(object{"type": "session", "id": "harness-session", "version": 4, "cwd": cwd})
	dsh := string(dsMeta) + "\n" + dsQuestion
	enc, err := zstd.NewWriter(nil, zstd.WithEncoderConcurrency(1))
	if err != nil {
		t.Fatal(err)
	}
	defer enc.Close()
	for i, root := range loc.dsh {
		folder := filepath.Join(root, "sessions", "encoded", "session-x")
		putLog(t, filepath.Join(folder, "session.jsonl"), dsh)
		putLog(t, filepath.Join(folder, "session.v00.jsonl"), "invalid")
		putLog(t, filepath.Join(folder, "session.v05.jsonl"), "invalid")
		if i == 1 {
			putLog(t, filepath.Join(folder, "session.v2.jsonl"), "earlier")
			putLog(t, filepath.Join(folder, "session.v4.jsonl.zstd"), string(enc.EncodeAll([]byte(dsh), nil)))
		}
	}
	loc.codex = append(loc.codex, loc.codex[1])
	h.lib.scan(loc, nil)
	snap := h.lib.current.Load()
	if snap.skipped != 0 || len(snap.ordered) != 9 {
		t.Fatalf("wrong count: %v / %d", snap.stats.counts, snap.skipped)
	}
	for _, agent := range []string{"Codex", "Antigravity", "DSH"} {
		if !snap.stats.detected[agent] || snap.stats.counts[agent] != 3 {
			t.Fatal(agent)
		}
	}
	var selected, compressed *Project
	ids := map[string]string{}
	for _, p := range h.allProjects() {
		l := p.logs[0]
		ids[l.path] = p.identity(l)
		if l.path == codex {
			selected = p
		}
		if l.format == "dsh-zstd" {
			compressed = p
		}
		page, e := l.page(-1, 32)
		if e != nil || len(page.List) != 1 || page.List[0].Text == "" {
			t.Fatal(l.agent, e)
		}
		if l.agent == "DSH" && l.format != "dsh-zstd" && strings.Contains(l.path, "Isolated") && !strings.Contains(p.Name, "隔离版") {
			t.Fatal("isolated root")
		}
	}
	if selected == nil || compressed == nil || selected.key != compressed.key || compressed.Name != "same project" {
		t.Fatal("cwd grouping")
	}
	first := snap.delta("", 0)
	if first["reset"] != true || first["more"] != false || len(first["rows"].([]object)) != 9 {
		t.Fatal(first)
	}
	h.lib.scan(loc, nil)
	if h.lib.current.Load().seq != snap.seq {
		t.Fatal("unexpected update on stable library")
	}
	restart := newLibrary()
	restart.scan(loc, nil)
	if restart.current.Load().delta(snap.epoch, snap.seq)["reset"] != true {
		t.Fatal("epoch not reset")
	}
	for _, item := range restart.current.Load().ordered {
		l := item.project.logs[0]
		if ids[l.path] != item.project.identity(l) {
			t.Fatal("unstable identity")
		}
	}
	putLog(t, filepath.Join(brain, "task.md"), "- [ ] 任务")
	path := compressed.logs[0].path
	f, e := os.OpenFile(path, os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		t.Fatal(e)
	}
	if _, e = f.Write(enc.EncodeAll([]byte(dsQuestion), nil)); e != nil {
		t.Fatal(e)
	}
	f.Close()
	f, e = os.OpenFile(codex, os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		t.Fatal(e)
	}
	if _, e = f.WriteString(answer); e != nil {
		t.Fatal(e)
	}
	f.Close()
	h.lib.scan(loc, nil)
	next := h.lib.current.Load()
	delta := next.delta(snap.epoch, snap.seq)
	if len(delta["rows"].([]object)) != 3 {
		t.Fatalf("expected only 3 changes: %v", delta)
	}
	for _, row := range delta["rows"].([]object) {
		item := row["thread"].(object)
		l := next.byKey[item["key"].(string)].project.logs[0]
		if ids[l.path] != item["identity"] {
			t.Fatal("append broke identity")
		}
		if l.agent == "Antigravity" && len(item["artifacts"].([]string)) != 1 {
			t.Fatal("artifact not rediscovered")
		}
		if l.agent == "DSH" {
			pg, err := l.page(-1, 32)
			if err != nil || len(pg.List) != 2 {
				t.Fatal("zstd append")
			}
		}
	}
	// Explicit grants win over automatic rows; disappearing roots send tombstones.
	h.projects = []*Project{selected}
	h.lib.scan(loc, h.projects)
	gone := h.lib.current.Load().delta(next.epoch, next.seq)["rows"].([]object)
	if len(gone) != 1 || gone[0]["gone"] != selected.logs[0].key || len(h.allProjects()) != 9 {
		t.Fatal("deduplication")
	}
	next = h.lib.current.Load()
	h.lib.scan(locations{}, nil)
	if len(h.lib.current.Load().delta(next.epoch, next.seq)["rows"].([]object)) != 8 {
		t.Fatal("removed roots")
	}
}

func TestHistoryRoutesAndReplacement(t *testing.T) {
	loc := isolated(t)
	file := putLog(t, filepath.Join(loc.codex[1], "sessions", "rollout-a.jsonl"), question)
	h := Host{lib: newLibrary()}
	h.lib.scan(loc, nil)
	tk := h.pair(h.rotate())
	p := h.allProjects()[0]
	l := p.logs[0]
	key := "?key=" + l.key + "&identity=" + p.identity(l)
	serve := func(method, route, token string, status int) string {
		t.Helper()
		req := httptest.NewRequest(method, "/v1/"+route, strings.NewReader("{}"))
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, req)
		if w.Code != status {
			t.Fatal(route, w.Code, status)
		}
		return w.Body.String()
	}
	serve("GET", "home", "", 401)
	serve("GET", "page"+key, "", 401)
	serve("GET", "page?key="+l.key, tk, 409)
	for _, route := range []string{"files", "file", "changes", "models", "receipt"} {
		serve("GET", route+key, tk, 403)
	}
	for _, route := range []string{"ask", "follow"} {
		serve("POST", route+key, tk, 403)
	}
	serve("GET", "files?key="+p.key, tk, 404)
	for _, route := range []string{"page" + key, "message" + key + "&id=0"} {
		if !strings.Contains(serve("GET", route, tk, 200), "自动识别") {
			t.Fatal("missing history")
		}
	}
	res, e := h.search(context.Background(), SearchRequest{Query: "自动", Agent: "Codex"})
	if e != nil || len(res["hits"].([]object)) != 1 {
		t.Fatal(e)
	}
	hit := res["hits"].([]object)[0]
	if !strings.Contains(serve("GET", "page"+key+"&at=0&mark="+hit["mark"].(string), tk, 200), "自动识别") {
		t.Fatal("jump")
	}
	h.showSlots()
	putLog(t, filepath.Join(loc.codex[0], "sessions", "rollout-new.jsonl"), question)
	h.lib.scan(loc, nil)
	if err := h.handoff([]string{"1"}); err != nil || h.mark.Identity != p.identity(l) {
		t.Fatal("stale slots", err)
	}
	info, _ := os.Stat(file)
	putLog(t, file, strings.Replace(question, "自动识别", "替换记录", 1))
	if e := os.Chtimes(file, info.ModTime(), info.ModTime()); e != nil {
		t.Fatal(e)
	}
	serve("GET", "page"+key, tk, 409)
	h.lib.scan(loc, nil)
	serve("GET", "page"+key, tk, 409)
	if data := serve("GET", "home", tk, 200); !strings.Contains(data, "替换记录") || strings.Contains(data, "\"summary\"") {
		t.Fatal("stale replacement")
	}
}

func TestLibraryScale(t *testing.T) {
	loc := isolated(t)
	const total = 2025
	for i := 0; i < total; i++ {
		path := putLog(t, filepath.Join(loc.codex[1], "sessions", "2026", "01", "02", fmt.Sprintf("rollout-%04d.jsonl", i)), question)
		if i == total-1 {
			ts := time.Now().Add(time.Hour)
			if err := os.Chtimes(path, ts, ts); err != nil {
				t.Fatal(err)
			}
		}
	}
	h := Host{lib: newLibrary()}
	start := time.Now()
	h.lib.scan(loc, nil)
	snap := h.lib.current.Load()
	if len(snap.ordered) != total || !strings.HasSuffix(snap.ordered[0].project.logs[0].path, "2024.jsonl") {
		t.Fatal("recent first")
	}
	cursor := uint64(0)
	seen := map[string]bool{}
	largest := 0
	for page := 0; page < 12; page++ {
		b := h.dashboard(snap.epoch, cursor)
		largest = max(largest, len(b))
		if len(b) > 4<<20 {
			t.Fatal("response limit")
		}
		d := snap.delta(snap.epoch, cursor)
		rows := d["rows"].([]object)
		if len(rows) > 192 {
			t.Fatal("batch size")
		}
		for _, r := range rows {
			id := r["thread"].(object)["key"].(string)
			if seen[id] {
				t.Fatal("duplicate")
			}
			seen[id] = true
		}
		cursor = d["cursor"].(uint64)
		if !d["more"].(bool) {
			break
		}
	}
	if len(seen) != total || cursor != snap.seq {
		t.Fatal("incomplete library")
	}
	quiet := h.dashboard(snap.epoch, cursor)
	if len(quiet) > 1024 || !bytes.Contains(quiet, []byte(`"rows":[]`)) {
		t.Fatal("nonempty refresh")
	}
	t.Logf("2025 fixtures, scan + serialize %s, max batch %d B, idle %d B", time.Since(start), largest, len(quiet))
}

func TestLargeCompressedWindow(t *testing.T) {
	loc := isolated(t)
	file := filepath.Join(loc.dsh[1], "sessions", "b", "s", "session.v4.jsonl.zstd")
	enc, e := zstd.NewWriter(nil, zstd.WithEncoderConcurrency(1))
	if e != nil {
		t.Fatal(e)
	}
	defer enc.Close()
	header := "{\"type\":\"session\",\"version\":4,\"id\":\"test\"}\n"
	data := enc.EncodeAll([]byte(header+dsQuestion), nil)
	padding := enc.EncodeAll([]byte(strings.Repeat("x", 1<<20)+"\n"), nil)
	for i := 0; i < 65; i++ {
		data = append(data, padding...)
	}
	next := strings.Replace(dsQuestion, "隔离会话", "最末一问", 1)
	// More than 32 KiB compressed so the index samples distinct head and tail.
	for i := 0; i < 400; i++ {
		data = enc.EncodeAll([]byte(dsQuestion), data)
	}
	data = enc.EncodeAll([]byte(next), data)
	putLog(t, file, string(data))
	h := Host{lib: newLibrary()}
	h.lib.scan(loc, nil)
	row := h.lib.current.Load().ordered[0]
	if row.data["thread"].(object)["title"] != "最末一问" {
		t.Fatal("missing compressed tail")
	}
	l := row.project.logs[0]
	pg, e := l.page(-1, 32)
	if e != nil || len(pg.List) != 32 || pg.List[31].Text != "最末一问" {
		t.Fatal(e, len(pg.List))
	}
	m, e := l.message(int64(len(header)))
	if e != nil || m.Text != "隔离会话" {
		t.Fatal("older compressed window", e)
	}
	pg, e = l.page(-1, 32)
	if e != nil || len(pg.List) != 32 || pg.List[31].Text != "最末一问" {
		t.Fatal("tail mutated", e)
	}
}

func TestCompatibilityAndEmptyPage(t *testing.T) {
	loc := isolated(t)
	response := `{"type":"response_item","payload":{"type":"message","role":"assistant","content":[{"type":"output_text","text":"legacy"}]}}` + "\n"
	tool := `{"type":"event_msg","payload":{"type":"exec_command_end"}}` + "\n"
	dir := filepath.Join(loc.codex[1], "sessions")
	putLog(t, filepath.Join(dir, "rollout-legacy.jsonl"), response+tool)
	putLog(t, filepath.Join(dir, "rollout-mixed.jsonl"), question+strings.Repeat("x", 110<<10)+"\n"+response+tool)
	h := Host{lib: newLibrary()}
	h.lib.scan(loc, nil)
	for _, p := range h.allProjects() {
		l := p.logs[0]
		page, e := l.page(-1, 32)
		if e != nil || len(page.List) == 0 {
			t.Fatal(e)
		}
		want := "legacy"
		if strings.Contains(l.path, "mixed") {
			want = "自动识别"
		}
		if page.List[0].Text != want {
			t.Fatal("wrong text", page.List)
		}
	}
	// The 4 MiB floor falls *inside* the only visible message.
	path := putLog(t, filepath.Join(dir, "rollout-edge.jsonl"), question+strings.Repeat("x", maxScan-len(question)/2)+"\n")
	l := openLog(path, "edge")
	page, e := l.page(-1, 32)
	if e != nil || len(page.List) > 0 || !page.More || page.Before != int64(len(question)) {
		t.Fatal(page, e)
	}
	page, e = l.page(page.Before, 32)
	if e != nil || len(page.List) != 1 || page.List[0].Text != "自动识别" {
		t.Fatal(page, e)
	}
}
