package main

import (
	"bytes"
	"encoding/json"
	"io"
	"os"
	"path/filepath"
	"strings"
)

// Windowed projection of DeepSeek Harness's append-only SessionEventMap.
// No raw arguments, streams, tool outputs, environment or injected context.
type turnSummary struct {
	Turn    int    `json:"turn"`
	Status  string `json:"status"`
	Steps   int    `json:"steps"`
	Calls   int    `json:"calls"`
	Errors  int    `json:"errors"`
	Input   int64  `json:"input"`
	Output  int64  `json:"output"`
	Metered bool   `json:"metered"`
	Offset  int64  `json:"offset"`
	Mark    string `json:"mark,omitempty"`
	Title   string `json:"title,omitempty"`
}
type eventData struct {
	Title   string
	Turn    *int
	Reason  struct{ Kind string }
	Todos   []struct{ Content, Status string }
	Files   []struct{ Path, Description string }
	Usage   *struct{ InputTokens, OutputTokens int64 }
	Message struct{ IsError bool }
}

func (l Log) harness() (object, error) {
	if l.agent != "DSH" {
		return nil, notAllowed
	}
	f, e := os.Open(l.path)
	if e != nil {
		return nil, e
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return nil, e
	}
	src, n, e := l.source(f, fi)
	if e != nil {
		return nil, e
	}
	start := max(int64(0), n-maxScan)
	buf := make([]byte, n-start)
	if _, e = src.ReadAt(buf, start); e != nil && e != io.EOF {
		return nil, e
	}
	out := object{"rev": revision(fi), "partial": start > 0}
	var current *turnSummary
	rows := []*turnSummary{}
	todos := []object{}
	files := []object{}
	offset := start
	for line := range bytes.Lines(buf) {
		at := offset
		offset += int64(len(line))
		if start > 0 && at == start || len(line) > 1<<20 {
			out["partial"] = true
			continue
		}
		raw := bytes.TrimSuffix(line, []byte("\n"))
		var ev struct {
			Type, Origin string
			Data         json.RawMessage
		}
		if json.Unmarshal(raw, &ev) != nil {
			continue
		}
		if ev.Type == "session" {
			switch ev.Origin {
			case "side", "subagent", "rewind":
				out["origin"] = ev.Origin
			}
			continue
		}
		if ev.Type == "user/message" && current != nil && current.Mark == "" {
			if m, ok := parseRow(raw, l.format, at); ok && m.Role == "me" {
				current.Offset = at
				current.Mark = m.Mark
				current.Title = brief(m.Text, 64)
			}
			continue
		}
		switch ev.Type {
		case "todo/write", "deliverables/presented", "session/title", "turn/start", "step/start", "tool/call", "tool/result", "assistant/message", "turn/end":
		default:
			continue
		}
		var d eventData
		if json.Unmarshal(ev.Data, &d) != nil {
			continue
		}
		switch ev.Type {
		case "session/title":
			out["title"] = brief(d.Title, 80)
		case "todo/write":
			todos = []object{}
			for _, item := range d.Todos {
				if len(todos) >= 100 {
					out["todoTruncated"] = true
					break
				}
				switch item.Status {
				case "pending", "in_progress", "completed":
					todos = append(todos, object{"status": item.Status, "content": brief(item.Content, 256)})
				}
			}
			if len(d.Todos) <= 100 {
				delete(out, "todoTruncated")
			}
			out["hasTodos"] = true
		case "deliverables/presented":
			for _, item := range d.Files {
				path := strings.ReplaceAll(item.Path, "\\", "/")
				base := filepath.Base(path)
				if base == "" || len(base) > 240 || !safe(base) {
					continue
				}
				row := object{"name": base, "description": brief(item.Description, 180)}
				if d.Turn != nil {
					row["turn"] = *d.Turn
				}
				files = append(files, row)
				if len(files) > 64 {
					files = files[1:]
					out["partial"] = true
				}
			}
		case "turn/start":
			if d.Turn == nil {
				continue
			}
			current = &turnSummary{Turn: *d.Turn}
			rows = append(rows, current)
			if len(rows) > 48 {
				rows = rows[1:]
				out["partial"] = true
			}
		default:
			if current == nil || d.Turn == nil || *d.Turn != current.Turn {
				continue
			}
			switch ev.Type {
			case "step/start":
				current.Steps++
			case "tool/call":
				current.Calls++
			case "tool/result":
				if d.Message.IsError {
					current.Errors++
				}
			case "assistant/message":
				if u := d.Usage; u != nil && u.InputTokens >= 0 && u.OutputTokens >= 0 {
					current.Metered = true
					current.Input += u.InputTokens
					current.Output += u.OutputTokens
				}
			case "turn/end":
				switch s := d.Reason.Kind; s {
				case "completed", "blocked", "error", "aborted", "max-tokens", "interrupted", "forked":
					current.Status = s
				default:
					current.Status = "ended"
				}
				current = nil
			}
		}
	}
	latest, ok := l.current()
	if !ok || revision(latest) != revision(fi) {
		return nil, notAllowed
	}
	out["todos"] = todos
	out["files"] = files
	out["turns"] = rows
	return out, nil
}
