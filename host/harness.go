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

// DSH stores consecutive Zstd frames. Keep only the latest decoded window
// in memory, independent of the total conversation length. Older windows
// are reconstructed against the caller's own verified file handle.
const harnessWindow = 2 * maxScan

var harnessSnapshot struct {
	sync.Mutex
	path, rev string
	size      int64
	data      []byte
}

func decoder(r io.Reader) (*zstd.Decoder, error) {
	return zstd.NewReader(r, zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxMemory(64<<20))
}

type dshReader struct {
	file                    *os.File
	compressed, size, start int64
	data                    []byte
	mu                      sync.Mutex
}

func (r *dshReader) ReadAt(dst []byte, offset int64) (int, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if offset < 0 {
		return 0, notAllowed
	}
	n := 0
	for n < len(dst) {
		if offset >= r.size {
			return n, io.EOF
		}
		if offset < r.start || offset >= r.start+int64(len(r.data)) {
			// Centre the cache around the requested byte for both paging directions.
			start := max(0, offset-maxScan)
			d, e := decoder(io.NewSectionReader(r.file, 0, r.compressed))
			if e != nil {
				return n, e
			}
			if _, e = io.CopyN(io.Discard, d, start); e != nil {
				d.Close()
				return n, e
			}
			data := make([]byte, min(int64(harnessWindow), r.size-start))
			_, e = io.ReadFull(d, data)
			d.Close()
			if e != nil {
				return n, e
			}
			r.start, r.data = start, data
		}
		got := copy(dst[n:], r.data[offset-r.start:])
		n += got
		offset += int64(got)
	}
	return n, nil
}

// Keep trailing blocks, without allocating a full window for small sessions.
func decodedTail(src io.Reader, limit int) ([]byte, int64, error) {
	var total int64
	var tail []byte
	chunk := make([]byte, min(limit, chunkSize))
	for {
		n, err := src.Read(chunk)
		total += int64(n)
		if len(tail)+n > limit {
			// Drop at least half a window to amortise copies. The retained
			// half still covers an entire backward reader page.
			tail = tail[:copy(tail, tail[len(tail)-limit/2:])]
		}
		tail = append(tail, chunk[:n]...)
		if err == io.EOF {
			return tail, total, nil
		}
		if err != nil {
			return nil, 0, err
		}
	}
}

func (l Log) source(f *os.File, fi os.FileInfo) (io.ReaderAt, int64, error) {
	if !l.matches(f, fi) {
		return nil, 0, notAllowed
	}
	if l.format != "dsh-zstd" {
		return f, fi.Size(), nil
	}
	cache := &harnessSnapshot
	cache.Lock()
	defer cache.Unlock()
	rev := l.origin.instance + ":" + l.origin.prefix + ":" + revision(fi)
	if cache.path != l.path || cache.rev != rev {
		d, e := decoder(io.NewSectionReader(f, 0, fi.Size()))
		if e != nil {
			return nil, 0, e
		}
		defer d.Close()
		data, size, e := decodedTail(d, harnessWindow)
		if e != nil || size == 0 {
			return nil, 0, errors.New("DSH 压缩记录损坏或未写完")
		}
		cache.path, cache.rev, cache.size, cache.data = l.path, rev, size, data
	}
	if int64(len(cache.data)) == cache.size {
		return bytes.NewReader(cache.data), cache.size, nil
	}
	return &dshReader{file: f, compressed: fi.Size(), size: cache.size, start: cache.size - int64(len(cache.data)), data: cache.data}, cache.size, nil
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
