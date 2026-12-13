package main

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
	"unicode/utf8"
)

const pageSize = 32
const maxScan = 4 << 20
const chunkSize = 64 << 10

type Message struct {
	Mark  string `json:"mark,omitempty"`
	Model string `json:"model,omitempty"`
	Long  bool   `json:"long,omitempty"`
	ID    int64  `json:"id"`
	Role  string `json:"role"`
	Text  string `json:"text"`
	Time  string `json:"time"`
}
type Page struct {
	Later  bool      `json:"later,omitempty"`
	List   []Message `json:"list"`
	Delta  bool      `json:"delta,omitempty"`
	Before int64     `json:"before"`
	More   bool      `json:"more"`
	Rev    string    `json:"rev"`
}
type Log struct {
	path, key, agent, format string
	origin                   origin
}
type rawRecord struct {
	Type, Timestamp, Source, Status string
	Created                         string `json:"created_at"`
	Content                         json.RawMessage
	Payload                         struct {
		Type, Message, Role string
		Content             []struct{ Type, Text string }
	}
}

func clip(x string, n int) string {
	if len(x) <= n {
		return x
	}
	for n > 0 && !utf8.RuneStart(x[n]) {
		n--
	}
	return x[:n] + "\n〔内容过长，请在原应用查看全文〕"
}
func parseRow(raw []byte, kind string, offset int64) (Message, bool) {
	m, ok := parseMessage(raw, kind, offset, false)
	if ok {
		m.Mark = fingerprint(raw)
	}
	return m, ok
}
func parseMessage(raw []byte, kind string, offset int64, full bool) (Message, bool) {
	var r rawRecord
	var m Message
	if len(raw) > 1<<20 || json.Unmarshal(raw, &r) != nil {
		return m, false
	}
	m.ID = offset
	m.Time = r.Timestamp
	switch kind {
	case "dsh", "dsh-zstd":
		if !parseHarness(raw, &m) {
			return m, false
		}
	case "ag":
		if r.Status == "DONE" && r.Source == "MODEL" {
			switch r.Type {
			case "RUN_COMMAND", "TOOL_CALL", "VIEW_FILE", "CODE_ACTION", "SEARCH_WEB", "CREATE_FILE", "EDIT_FILE", "LIST_DIRECTORY":
				m.Role = "activity"
				m.Time = r.Created
				m.Text = map[string]string{"RUN_COMMAND": "运行命令", "TOOL_CALL": "工具调用", "VIEW_FILE": "阅读文件", "CODE_ACTION": "处理代码", "SEARCH_WEB": "检索网页", "CREATE_FILE": "创建文件", "EDIT_FILE": "编辑文件", "LIST_DIRECTORY": "查看目录"}[r.Type]
				return m, true
			}
		}
		if r.Status != "" && r.Status != "DONE" {
			return m, false
		}
		if json.Unmarshal(r.Content, &m.Text) != nil {
			return m, false
		}
		m.Time = r.Created
		if r.Type == "USER_INPUT" && (r.Source == "USER_EXPLICIT" || r.Source == "") {
			m.Role = "me"
			if _, a, ok := strings.Cut(m.Text, "<USER_REQUEST>"); ok {
				m.Text, _, _ = strings.Cut(a, "</USER_REQUEST>")
			}
			m.Text, _, _ = strings.Cut(m.Text, "<ADDITIONAL_METADATA>")
		} else if r.Type == "PLANNER_RESPONSE" && (r.Source == "MODEL" || r.Source == "") {
			m.Role = "agent"
		} else {
			return m, false
		}
	case "event":
		if r.Type != "event_msg" {
			return m, false
		}
		switch r.Payload.Type {
		case "exec_command_end", "patch_apply_end", "mcp_tool_call_end", "web_search_end":
			m.Role = "activity"
			m.Text = map[string]string{"exec_command_end": "运行命令", "patch_apply_end": "应用改动", "mcp_tool_call_end": "工具调用", "web_search_end": "检索网页"}[r.Payload.Type]
			var outcome struct {
				Payload struct {
					Exit    *int `json:"exit_code"`
					Success *bool
				}
			}
			if json.Unmarshal(raw, &outcome) == nil {
				if outcome.Payload.Exit != nil {
					m.Text += fmt.Sprintf("  ·  退出码 %d", *outcome.Payload.Exit)
				}
				if outcome.Payload.Success != nil && !*outcome.Payload.Success {
					m.Text += "  ·  未成功"
				}
			}
			return m, true
		}
		if r.Payload.Type == "user_message" {
			m.Role = "me"
		} else if r.Payload.Type == "agent_message" {
			m.Role = "agent"
		} else {
			return m, false
		}
		m.Text = r.Payload.Message
	case "response":
		if r.Type != "response_item" || r.Payload.Type != "message" {
			return m, false
		}
		if r.Payload.Role == "user" {
			m.Role = "me"
		} else if r.Payload.Role == "assistant" {
			m.Role = "agent"
		} else {
			return m, false
		}
		var parts []string
		for _, a := range r.Payload.Content {
			if a.Type == "input_text" || a.Type == "output_text" {
				parts = append(parts, a.Text)
			}
		}
		m.Text = strings.Join(parts, "\n")
	default:
		return m, false
	}
	x := strings.TrimSpace(m.Text)
	if strings.HasPrefix(x, "<environment_context>") || strings.HasPrefix(x, "# AGENTS.md instructions") || strings.HasPrefix(x, "<permissions instructions>") {
		return m, false
	}
	if full {
		m.Text = clip(x, 256<<10)
	} else {
		m.Long = len(x) > 12000
		if m.Long {
			for n := 12000; n > 0; n-- {
				if utf8.RuneStart(x[n]) {
					x = x[:n]
					break
				}
			}
		}
		m.Text = x
	}
	return m, m.Text != ""
}

func openLog(path, key string) Log {
	t := Log{path, key, "Codex", "event", bind(path)}
	name := strings.ToLower(filepath.Base(path))
	if strings.HasSuffix(name, ".jsonl.zstd") {
		t.agent = "DSH"
		t.format = "dsh-zstd"
		return t
	}
	if strings.EqualFold(filepath.Base(path), "transcript.jsonl") {
		t.agent = "Antigravity"
		t.format = "ag"
		return t
	}
	f, err := os.Open(path)
	if err != nil {
		return t
	}
	defer f.Close()
	if name == "session.jsonl" || strings.HasPrefix(name, "session.v") {
		var header struct {
			Type    string
			Version *int
		}
		if json.NewDecoder(io.LimitReader(f, 1<<20)).Decode(&header) == nil && header.Type == "session" && header.Version != nil {
			t.agent = "DSH"
			t.format = "dsh"
			return t
		}
	}
	ss, err := f.Stat()
	if err != nil {
		return t
	}
	buf := make([]byte, min(int64(524288), ss.Size()))
	_, _ = f.ReadAt(buf, ss.Size()-int64(len(buf)))
	for row := range bytes.Lines(buf) {
		if bytes.Contains(row, []byte("/message")) {
			if _, ok := parseRow(row, "dsh", 0); ok {
				t.agent = "DSH"
				t.format = "dsh"
				return t
			}
		}
		if _, ok := parseRow(row, "event", 0); ok {
			return t
		}
		if _, ok := parseRow(row, "response", 0); ok {
			t.format = "response"
		}
		if _, ok := parseRow(row, "ag", 0); ok {
			t.agent = "Antigravity"
			t.format = "ag"
			break
		}
	}
	return t
}
func revision(fi os.FileInfo) string { return fmt.Sprintf("%x.%x", fi.Size(), fi.ModTime().UnixNano()) }

// Use byte offsets, not page numbers, so tail appends never shift older pages.
func (t Log) page(before int64, limit int) (Page, error) {
	return t.readPage(before, limit, false)
}
func (t Log) readPage(before int64, limit int, full bool) (Page, error) {
	out := Page{List: []Message{}}
	f, e := os.Open(t.path)
	if e != nil {
		return out, e
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return out, e
	}
	out.Rev = revision(fi)
	reader, size, e := t.source(f, fi)
	if e != nil {
		return out, e
	}
	if before < 0 || before > size {
		before = size
	}
	floor := max(0, before-maxScan)
	pos := before
	// An empty scan window may start inside the only visible JSONL row.
	// Page back to its terminating newline, not a truncated fragment.
	boundary := before
	var suffix []byte
	buf := make([]byte, chunkSize)
	for pos > floor {
		n := int(min(int64(chunkSize), pos-floor))
		pos -= int64(n)
		if _, e = reader.ReadAt(buf[:n], pos); e != nil {
			return out, e
		}
		part := buf[:n]
		end := len(part)
		for {
			idx := bytes.LastIndexByte(part[:end], '\n')
			if idx < 0 && pos > 0 {
				if len(suffix) <= 1<<20 {
					suffix = append(append(make([]byte, 0, end+len(suffix)), part[:end]...), suffix...)
				}
				break
			}
			start := idx + 1
			if idx >= 0 {
				boundary = pos + int64(start)
			}
			off := pos + int64(start)
			raw := part[start:end]
			if len(suffix) > 0 {
				raw = append(raw[:len(raw):len(raw)], suffix...)
				suffix = nil
			}
			if m, ok := parseMessage(raw, t.format, off, full); ok {
				m.Mark = fingerprint(raw)
				if len(out.List) == limit {
					out.More = true
					goto done
				}
				out.List = append(out.List, m)
			}
			if idx < 0 {
				break
			}
			end = idx
		}
	}
	if floor > 0 {
		out.More = true
	}
done:
	if len(out.List) > 0 {
		out.Before = out.List[len(out.List)-1].ID
	} else if floor > 0 {
		out.Before = floor
		if boundary < before && boundary-floor <= 1<<20 {
			out.Before = boundary
		}
	}
	for a, b := 0, len(out.List)-1; a < b; a, b = a+1, b-1 {
		out.List[a], out.List[b] = out.List[b], out.List[a]
	}
	return out, nil
}
func (t Log) card() map[string]any {
	obj := map[string]any{"key": t.key, "agent": t.agent, "title": "暂无可显示的对话", "stamp": int64(0), "rev": "missing", "hint": "检查文件路径或等待下一条消息"}
	fi, e := os.Stat(t.path)
	if e != nil {
		return obj
	}
	obj["rev"] = revision(fi)
	obj["stamp"] = fi.ModTime().UnixMilli()
	page, e := t.page(-1, 32)
	if t.agent == "Codex" {
		t.codexContext(obj)
		obj["turn"] = t.turnStatus()
	}
	for i := len(page.List) - 1; i >= 0; i-- {
		if page.List[i].Model != "" {
			obj["model"] = page.List[i].Model
			break
		}
	}
	if e != nil && t.format == "dsh-zstd" {
		obj["hint"] = e.Error()
	}
	if e != nil {
		return obj
	}
	if n := len(page.List); n > 0 {
		last := page.List[n-1]
		obj["tail"] = last.Mark
		stamp := last.Time
		for i := n - 1; i >= 0; i-- {
			if page.List[i].Role != "activity" {
				last = page.List[i]
				break
			}
		}
		title := last.Text
		for i := n - 1; i >= 0; i-- {
			if page.List[i].Role == "me" {
				title = page.List[i].Text
				break
			}
		}
		obj["title"] = brief(title, 55)
		obj["hint"] = brief(last.Text, 110)
		if tm, err := time.Parse(time.RFC3339Nano, stamp); err == nil {
			obj["stamp"] = tm.UnixMilli()
		}
	}
	return obj
}
func brief(s string, limit int) string {
	a := []rune(strings.Join(strings.Fields(s), " "))
	if len(a) > limit {
		return string(a[:limit]) + "…"
	}
	return string(a)
}

// Only re-read a row at an exact JSONL boundary; apply the same role filter as paging.
func (t Log) message(offset int64) (Message, error) {
	f, e := os.Open(t.path)
	if e != nil || offset < 0 {
		if e == nil {
			f.Close()
		}
		return Message{}, notAllowed
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return Message{}, notAllowed
	}
	reader, size, e := t.source(f, fi)
	if e != nil || offset >= size {
		return Message{}, notAllowed
	}
	if offset > 0 {
		var one [1]byte
		if _, e = reader.ReadAt(one[:], offset-1); e != nil || one[0] != '\n' {
			return Message{}, notAllowed
		}
	}
	r := bufio.NewReaderSize(io.NewSectionReader(reader, offset, (1<<20)+2), 65536)
	line, e := r.ReadBytes('\n')
	if e != nil && e != io.EOF {
		return Message{}, notAllowed
	}
	raw := bytes.TrimSuffix(line, []byte("\n"))
	m, ok := parseMessage(raw, t.format, offset, true)
	m.Mark = fingerprint(raw)
	if !ok {
		return Message{}, notAllowed
	}
	return m, nil
}

// notLoaded in an independent app-server is not evidence that a desktop turn ended.
func (t Log) active() bool { return t.turnStatus() != "closed" }
func (t Log) turnStatus() string {
	f, e := os.Open(t.path)
	if e != nil {
		return "missing"
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil || !t.matches(f, fi) {
		return "missing"
	}
	tail := make([]byte, min(fi.Size(), int64(maxScan)))
	if _, e = f.ReadAt(tail, fi.Size()-int64(len(tail))); e != nil {
		return "missing"
	}
	for len(tail) > 0 {
		i := bytes.LastIndexByte(tail, '\n')
		row := tail[i+1:]
		var r struct {
			Type    string
			Payload struct{ Type string }
		}
		if bytes.Contains(row, []byte("event_msg")) && json.Unmarshal(row, &r) == nil && r.Type == "event_msg" {
			switch r.Payload.Type {
			case "task_complete", "turn_aborted", "turn_complete":
				return "closed"
			case "task_started", "turn_started":
				return "open"
			}
		}
		if i < 0 {
			break
		}
		tail = tail[:i]
	}
	return "unknown"
}

// Only the public model and effort labels; never forward the rest of turn_context.
func (l Log) codexContext(o object) {
	f, e := os.Open(l.path)
	if e != nil {
		return
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return
	}
	buf := make([]byte, min(int64(512<<10), fi.Size()))
	if _, e = f.ReadAt(buf, fi.Size()-int64(len(buf))); e != nil {
		return
	}
	for line := range bytes.Lines(buf) {
		if !bytes.Contains(line, []byte("turn_context")) {
			continue
		}
		var row struct {
			Type    string
			Payload struct{ Model, Effort string }
		}
		if json.Unmarshal(line, &row) == nil && row.Type == "turn_context" && row.Payload.Model != "" {
			o["model"] = brief(row.Payload.Model, 64)
			o["effort"] = brief(row.Payload.Effort, 24)
		}
	}
}
