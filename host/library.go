package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// One writer owns discovery. Each reader takes an immutable snapshot; no scan,
// decompression, or full history serialization is needed for a quiet poll.
type historyRow struct {
	seq, ordinal uint64
	rev          string
	project      *Project
	data         object
}
type snapshot struct {
	epoch       string
	seq         uint64
	byKey       map[string]*historyRow
	ordered     []*historyRow
	searchOrder []*historyRow
	stats       inventory
	loading     bool
	skipped     int
}
type library struct {
	current atomic.Pointer[snapshot]
	wake    chan struct{}
	dirty   sync.Map
	// Revalidate a rotating slice even when metadata is unchanged.
	audit uint64
}

func newLibrary() *library {
	l := &library{wake: make(chan struct{}, 1)}
	l.current.Store(&snapshot{epoch: fmt.Sprint(time.Now().UnixNano()), byKey: map[string]*historyRow{}, loading: true})
	return l
}
func (lib *library) retry(key string) {
	lib.dirty.Store(key, true)
	select {
	case lib.wake <- struct{}{}:
	default:
	}
}
func (lib *library) scan(loc locations, fixed []*Project) {
	lib.audit++
	old := lib.current.Load()
	files := discover(loc, fixed)
	if old.loading || len(old.stats.files) != len(files.files) {
		files.print()
	}
	rows := make(map[string]*historyRow, len(files.files))
	seq := old.seq
	skips := 0
	publish := func(loading bool) {
		s := &snapshot{epoch: old.epoch, seq: seq, stats: files, loading: loading, skipped: skips, byKey: make(map[string]*historyRow, len(rows))}
		for k, row := range rows {
			s.byKey[k] = row
			s.ordered = append(s.ordered, row)
			if row.project != nil {
				s.searchOrder = append(s.searchOrder, row)
			}
		}
		sort.Slice(s.ordered, func(i, j int) bool { return s.ordered[i].seq < s.ordered[j].seq })
		sort.Slice(s.searchOrder, func(i, j int) bool { return s.searchOrder[i].ordinal < s.searchOrder[j].ordinal })
		lib.current.Store(s)
	}
	for i, c := range files.files {
		prev := old.byKey[c.key]
		_, recheck := lib.dirty.LoadAndDelete(c.key)
		if prev != nil && prev.project != nil && prev.rev == c.rev && !recheck && (prev.ordinal%32 != lib.audit%32 || prev.project.logs[0].valid()) {
			rows[c.key] = prev
		} else if p, data := buildRow(c); p != nil {
			seq++
			ordinal := seq
			if prev != nil && prev.project != nil {
				ordinal = prev.ordinal
			}
			rows[c.key] = &historyRow{seq: seq, ordinal: ordinal, rev: c.rev, project: p, data: data}
		} else {
			skips++
		}
		if old.loading && (i == 31 || (i+1)%384 == 0) {
			publish(true)
		}
	}
	for k, r := range old.byKey {
		if _, ok := rows[k]; ok {
			continue
		}
		if r.project == nil {
			rows[k] = r
			continue
		}
		seq++
		rows[k] = &historyRow{seq: seq, data: object{"gone": k}}
	}
	publish(false)
}
func (s *snapshot) delta(epoch string, after uint64) object {
	reset := s.epoch != epoch || after > s.seq
	if reset {
		after = 0
	}
	start := sort.Search(len(s.ordered), func(i int) bool { return s.ordered[i].seq > after })
	end := min(start+192, len(s.ordered))
	rows := make([]object, 0, end-start)
	for _, item := range s.ordered[start:end] {
		rows = append(rows, item.data)
		after = item.seq
	}
	return object{"epoch": s.epoch, "cursor": after, "reset": reset, "more": end < len(s.ordered), "rows": rows,
		"loading": s.loading, "counts": s.stats.counts, "detected": s.stats.detected, "total": len(s.stats.files),
		"skipped": s.skipped + s.stats.skipped}
}
func (h *Host) allProjects() []*Project {
	if h.lib == nil {
		return h.projects
	}
	s := h.lib.current.Load()
	out := make([]*Project, 0, len(h.projects)+len(s.ordered))
	out = append(out, h.projects...)
	for _, r := range s.searchOrder {
		if r.project != nil {
			out = append(out, r.project)
		}
	}
	return out
}

// Tool events alone do not identify the transcript format. Prefer event
// text when a mixed Codex file has a long tail of tool output.
func hasEventText(src io.ReaderAt, size int64) bool {
	if size <= 96<<10 {
		return false
	}
	length := min(size, int64(512<<10))
	buf := make([]byte, length)
	for _, start := range []int64{0, size - length} {
		if _, err := src.ReadAt(buf, start); err != nil {
			continue
		}
		for line := range bytes.Lines(buf) {
			if !bytes.Contains(line, []byte("event_msg")) {
				continue
			}
			if m, ok := parseRow(line, "event", 0); ok && m.Role != "activity" {
				return true
			}
		}
		if length == size {
			break
		}
	}
	return false
}

// Only bounded public display fields are indexed. A cwd is a grouping hint,
// never a directory grant. Archived projects need not still exist on disk.
func buildRow(c candidate) (*Project, object) {
	if !plainTree(filepath.Dir(c.path)) {
		return nil, nil
	}
	fi, e := os.Lstat(c.path)
	if e != nil || !fi.Mode().IsRegular() {
		return nil, nil
	}
	l := Log{path: c.path, key: c.key, agent: c.agent, format: c.format, origin: bind(c.path)}
	if l.origin.file == nil {
		return nil, nil
	}
	f, e := os.Open(c.path)
	if e != nil {
		return nil, nil
	}
	defer f.Close()
	info, e := f.Stat()
	if e != nil {
		return nil, nil
	}
	if !l.matches(f, info) {
		return nil, nil
	}
	var src io.ReaderAt = f
	size := info.Size()
	if l.format == "dsh-zstd" {
		// Only a small, decoded prefix on discovery. Full paging is lazy.
		d, err := decoder(io.NewSectionReader(f, 0, size))
		if err != nil {
			return nil, nil
		}
		prefix, err := io.ReadAll(io.LimitReader(d, 96<<10))
		d.Close()
		if len(prefix) == 0 || err != nil && bytes.IndexByte(prefix, '\n') < 0 {
			return nil, nil
		}
		first, _, _ := bytes.Cut(prefix, []byte("\n"))
		l.origin.header = fingerprint(first)
		if len(prefix) == 96<<10 {
			// Each new DSH event is normally a separate frame. Probe a
			// bounded compressed tail; never unpack the whole file here.
			small := make([]byte, min(size, int64(32<<10)))
			if _, err := f.ReadAt(small, size-int64(len(small))); err == nil {
				magic := []byte{0x28, 0xb5, 0x2f, 0xfd}
				if i := bytes.Index(small, magic); i >= 0 {
					if end, err := decoder(bytes.NewReader(small[i:])); err == nil {
						latest, n, e := decodedTail(io.LimitReader(end, (1<<20)+1), 192<<10)
						end.Close()
						if e == nil && n <= 1<<20 && len(latest) > 0 {
							prefix = append(append(prefix, '\n'), latest...)
						}
					}
				}
			}
		}
		src = bytes.NewReader(prefix)
		size = int64(len(prefix))
	}
	id, cwd, title, hint, tail, model := "", "", "", "", "", ""
	if l.agent == "Antigravity" {
		id = agID(l.path)
	} else {
		var header struct {
			Type, ID, Cwd string
			Payload       struct{ ID, Cwd string }
		}
		if json.NewDecoder(io.NewSectionReader(src, 0, min(size, int64(2<<20)))).Decode(&header) == nil {
			if l.agent == "Codex" && header.Type == "session_meta" {
				id, cwd = header.Payload.ID, header.Payload.Cwd
			}
			if l.agent == "DSH" && header.Type == "session" {
				id, cwd = header.ID, header.Cwd
			}
		}
	}
	if !uuid.MatchString(id) {
		if l.agent == "DSH" && id != "" {
			id = fingerprint([]byte(id))
		} else {
			id = ""
		}
	}
	buf := make([]byte, min(int64(96<<10), size))
	if _, err := src.ReadAt(buf, size-int64(len(buf))); err != nil {
		return nil, nil
	}
	if int64(len(buf)) < size {
		if i := bytes.IndexByte(buf, '\n'); i >= 0 {
			buf = buf[i+1:]
		} else {
			buf = nil
		}
	}
	var prior object
	effort := ""
	if l.agent == "Codex" {
		for line := range bytes.Lines(buf) {
			if bytes.Contains(line, []byte("turn_context")) {
				var row struct {
					Type    string
					Payload struct{ Model, Effort string }
				}
				if json.Unmarshal(line, &row) == nil && row.Type == "turn_context" && row.Payload.Model != "" {
					model = brief(row.Payload.Model, 64)
					effort = brief(row.Payload.Effort, 24)
				}
			}
		}
	}
	rows := bytes.Split(buf, []byte("\n"))
	for i := len(rows) - 1; i >= 0; i-- {
		raw := rows[i]
		if len(raw) == 0 {
			continue
		}
		m, ok := parseRow(raw, l.format, 0)
		if !ok {
			if l.agent == "Codex" && prior == nil && bytes.Contains(raw, []byte("response_item")) {
				if msg, found := parseRow(raw, "response", 0); found {
					prior = object{"hint": brief(msg.Text, 90), "tail": msg.Mark}
				}
			}
			continue
		}
		if tail == "" {
			tail = m.Mark
		}
		if model == "" && m.Model != "" {
			model = brief(m.Model, 64)
		}
		if hint == "" && m.Role != "activity" {
			hint = brief(m.Text, 86)
		}
		if m.Role == "me" {
			title = brief(m.Text, 56)
			break
		}
	}
	if hint == "" && prior != nil && !hasEventText(src, size) {
		l.format = "response"
		hint = prior["hint"].(string)
		tail = prior["tail"].(string)
	}
	if title == "" {
		title = hint
	}
	if title == "" {
		title = c.agent + "  ·  " + info.ModTime().Format("01-02 15:04")
	}
	if hint == "" {
		hint = "点开读取历史消息"
	}
	group, name := c.source, c.source
	if filepath.IsAbs(cwd) && filepath.Dir(cwd) != cwd {
		group = canonical(cwd)
		name = brief(filepath.Base(cwd), 56)
		if strings.Contains(c.source, "隔离版") {
			group = c.source + ":" + group
			name += " · 隔离版"
		}
	}
	target := Target{ID: id, Source: c.source, Kind: "open"}
	p := &Project{Name: name, key: "g-" + fingerprint([]byte(group)), Root: group, logs: []Log{l}, targets: map[string]Target{c.key: target}, Artifacts: c.agent == "Antigravity"}
	card := object{"key": c.key, "agent": c.agent, "title": title, "hint": hint, "stamp": info.ModTime().UnixMilli(), "rev": revision(info), "tail": tail, "history": true}
	if model != "" {
		card["model"] = model
		if effort != "" {
			card["effort"] = effort
		}
	}
	return p, object{"group": p.key, "name": name, "thread": p.decorate(l, card)}
}
