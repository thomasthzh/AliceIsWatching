package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/klauspost/compress/zstd"
)

// Keep one bounded, read-only snapshot in RAM. Never write a decompressed log to disk.
var harnessSnapshot struct {
	sync.Mutex
	path, rev string
	data      []byte
}

func (l Log) source(f *os.File, fi os.FileInfo) (io.ReaderAt, int64, error) {
	if !l.matches(f, fi) {
		return nil, 0, notAllowed
	}
	if l.format != "dsh-zstd" {
		return f, fi.Size(), nil
	}
	const capBytes = 64 << 20
	bad := errors.New("DSH 压缩记录损坏、未写完或展开超过 64 MiB")
	cache := &harnessSnapshot
	cache.Lock()
	defer cache.Unlock()
	rev := revision(fi)
	if cache.path != l.path || cache.rev != rev {
		d, e := zstd.NewReader(io.LimitReader(f, fi.Size()), zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxMemory(capBytes))
		if e != nil {
			return nil, 0, bad
		}
		defer d.Close()
		data, e := io.ReadAll(io.LimitReader(d, capBytes+1))
		if e != nil || len(data) > capBytes {
			return nil, 0, bad
		}
		cache.path = l.path
		cache.rev = rev
		cache.data = data
	}
	return bytes.NewReader(cache.data), int64(len(cache.data)), nil
}

type dshMessage struct {
	Role    string
	Source  struct{ Kind, Model string }
	Content []struct{ Type, Text, Name string }
	IsError bool
}

func parseHarness(raw []byte, m *Message) bool {
	var ev struct {
		Type string
		Time int64
		Data json.RawMessage
	}
	if json.Unmarshal(raw, &ev) != nil {
		return false
	}
	var msg dshMessage
	switch ev.Type {
	case "user/message":
		if json.Unmarshal(ev.Data, &msg) != nil || msg.Role != "user" || msg.Source.Kind != "user" {
			return false
		}
		m.Role = "me"
	case "assistant/message", "tool/result":
		var data struct{ Message dshMessage }
		if json.Unmarshal(ev.Data, &data) != nil {
			return false
		}
		msg = data.Message
		if ev.Type == "tool/result" {
			if msg.Role != "tool" || !msg.IsError {
				return false
			}
			m.Role = "activity"
			m.Text = "工具执行失败"
		} else {
			if msg.Role != "assistant" {
				return false
			}
			m.Role = "agent"
			m.Model = brief(msg.Source.Model, 64)
		}
	default:
		return false
	}
	if ev.Time > 0 {
		m.Time = time.UnixMilli(ev.Time).UTC().Format(time.RFC3339Nano)
	}
	var parts, tools []string
	for _, b := range msg.Content {
		if b.Type == "text" && m.Role != "activity" {
			parts = append(parts, b.Text)
		}
		if b.Type == "tool-call" && m.Role == "agent" && b.Name != "" && len(tools) < 16 {
			tools = append(tools, brief(b.Name, 60))
		}
	}
	if len(parts) > 0 {
		m.Text = strings.Join(parts, "\n")
	}
	if len(tools) > 0 && strings.TrimSpace(m.Text) == "" {
		m.Text = strings.Join(tools, " · ")
		m.Role = "activity"
	}
	return m.Text != ""
}
