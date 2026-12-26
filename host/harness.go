package main

import (
	"bytes"
	"container/list"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/klauspost/compress/zstd"
)

// DSH stores consecutive Zstd frames. Keep sharded LRU decoded windows and a
// compressed frame offset index bounded to <= 64 MiB total across shards (P0-06).
// Half-frame safe decoding preserves all complete lines before any truncated tail frame.
const (
	harnessWindow      = 2 * maxScan
	zstdCacheMaxBytes  = 64 << 20 // 64 MiB frame window cache budget
	zstdCacheMaxEntry  = 16
	zstdMaxDecompBytes = 256 << 20 // separate cumulative output cap
)

var zstdFrameMagic = []byte{0x28, 0xb5, 0x2f, 0xfd}

type frameEntry struct {
	compOffset int64
	rawOffset  int64
	rawLen     int64
}

type zstdCacheItem struct {
	key        string
	path       string
	rev        string
	size       int64
	data       []byte
	frameIndex []frameEntry
}

type zstdLRUCache struct {
	mu         sync.Mutex
	order      *list.List
	byKey      map[string]*list.Element
	totalBytes int64
}

var harnessLRU = &zstdLRUCache{
	order: list.New(),
	byKey: map[string]*list.Element{},
}

func (c *zstdLRUCache) get(key string) *zstdCacheItem {
	c.mu.Lock()
	defer c.mu.Unlock()
	if el, ok := c.byKey[key]; ok {
		c.order.MoveToFront(el)
		return el.Value.(*zstdCacheItem)
	}
	return nil
}

func (c *zstdLRUCache) put(item *zstdCacheItem) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if el, ok := c.byKey[item.key]; ok {
		old := el.Value.(*zstdCacheItem)
		c.totalBytes -= int64(len(old.data))
		el.Value = item
		c.totalBytes += int64(len(item.data))
		c.order.MoveToFront(el)
	} else {
		el := c.order.PushFront(item)
		c.byKey[item.key] = el
		c.totalBytes += int64(len(item.data))
	}
	for c.order.Len() > zstdCacheMaxEntry || (c.totalBytes > zstdCacheMaxBytes && c.order.Len() > 1) {
		back := c.order.Back()
		if back == nil {
			break
		}
		old := back.Value.(*zstdCacheItem)
		c.totalBytes -= int64(len(old.data))
		delete(c.byKey, old.key)
		c.order.Remove(back)
	}
}

func decoder(r io.Reader) (*zstd.Decoder, error) {
	return zstd.NewReader(r, zstd.WithDecoderConcurrency(1), zstd.WithDecoderMaxMemory(64<<20))
}

// decodeHalfFrameSafe decodes consecutive Zstd frames, retaining the latest `windowLimit`
// bytes and safely stopping at the last complete LF line if the trailing frame is truncated
// (half-frame safe prefix, P0-06).
func decodeHalfFrameSafe(r io.Reader, windowLimit int) ([]byte, int64, bool, error) {
	d, err := decoder(r)
	if err != nil {
		return nil, 0, false, err
	}
	defer d.Close()

	var total int64
	var tail []byte
	chunk := make([]byte, min(windowLimit, chunkSize))
	truncated := false
	for {
		n, rerr := d.Read(chunk)
		if n > 0 {
			if total+int64(n) > zstdMaxDecompBytes {
				n = int(zstdMaxDecompBytes - total)
				truncated = true
			}
			total += int64(n)
			if len(tail)+n > windowLimit {
				tail = tail[:copy(tail, tail[len(tail)-windowLimit/2:])]
			}
			tail = append(tail, chunk[:n]...)
			if truncated {
				break
			}
		}
		if rerr == io.EOF {
			break
		}
		if rerr != nil {
			// Half-frame / truncated tail encountered: preserve complete LF prefix if any bytes were decoded.
			if total == 0 {
				return nil, 0, false, rerr
			}
			truncated = true
			break
		}
	}
	if truncated {
		// Trim any partial trailing JSONL line so callers only see complete LF-terminated lines.
		if idx := bytes.LastIndexByte(tail, '\n'); idx >= 0 {
			drop := int64(len(tail) - (idx + 1))
			tail = tail[:idx+1]
			total -= drop
		} else {
			tail = nil
			total = 0
		}
	}
	return tail, total, truncated, nil
}

// scanZstdFrameOffsets scans compressed bytes for Zstd frame magic headers to build
// a lightweight seek index.
func scanZstdFrameOffsets(f *os.File, compSize int64) []int64 {
	var offsets []int64
	const step = 64 << 10
	buf := make([]byte, step+4)
	var pos int64
	for pos < compSize && len(offsets) < 4096 {
		toRead := int(min(int64(step+4), compSize-pos))
		n, err := f.ReadAt(buf[:toRead], pos)
		if n < 4 {
			break
		}
		searchLimit := min(n, step+3)
		for i := 0; i <= searchLimit-4; i++ {
			if bytes.Equal(buf[i:i+4], zstdFrameMagic) {
				off := pos + int64(i)
				if len(offsets) == 0 || offsets[len(offsets)-1] != off {
					offsets = append(offsets, off)
				}
			}
		}
		if err != nil && err != io.EOF {
			break
		}
		pos += step
	}
	return offsets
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
			gotRead, e := io.ReadFull(d, data)
			d.Close()
			if e != nil && !errors.Is(e, io.ErrUnexpectedEOF) && !errors.Is(e, io.EOF) {
				return n, e
			}
			if gotRead == 0 {
				return n, io.EOF
			}
			r.start, r.data = start, data[:gotRead]
		}
		got := copy(dst[n:], r.data[offset-r.start:])
		if got == 0 {
			return n, io.EOF
		}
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
	rev := l.origin.instance + ":" + l.origin.prefix + ":" + revision(fi)
	cacheKey := l.path + "|" + rev
	item := harnessLRU.get(cacheKey)
	if item == nil {
		data, size, _, err := decodeHalfFrameSafe(io.NewSectionReader(f, 0, fi.Size()), harnessWindow)
		if err != nil || size == 0 {
			return nil, 0, errors.New("DSH 压缩记录损坏或未写完")
		}
		item = &zstdCacheItem{
			key:  cacheKey,
			path: l.path,
			rev:  rev,
			size: size,
			data: data,
		}
		harnessLRU.put(item)
	}
	if int64(len(item.data)) == item.size {
		return bytes.NewReader(item.data), item.size, nil
	}
	return &dshReader{file: f, compressed: fi.Size(), size: item.size, start: item.size - int64(len(item.data)), data: item.data}, item.size, nil
}

type dshMessage struct {
	Role     string
	Source   struct{ Kind, Model string }
	Content  []struct{ Type, Text, Name, ID, CallID string }
	IsError  bool
	ExitCode *int `json:"exitCode"`
	ExitAlt  *int `json:"exit_code"`
}

// parseHarness preserves exact v1.2 allowlisted paging behavior (so TestDSHRecords stays 100% green).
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

// =============================================================================
// Protocol v2 ReadingBlock Representation & Desktop-Faithful Parsers (P0-06)
// =============================================================================

// ReadingBlock matches protocol/v2/schema.json#/$defs/ReadingBlock.
type ReadingBlock struct {
	BlockID          string         `json:"blockId"`
	ItemID           string         `json:"itemId"`
	TurnID           string         `json:"turnId,omitempty"`
	Role             string         `json:"role"`
	InjectionSource  string         `json:"injectionSource,omitempty"`
	Kind             string         `json:"kind"`
	Closed           bool           `json:"closed"`
	Text             string         `json:"text,omitempty"`
	ToolName         string         `json:"toolName,omitempty"`
	ToolCallID       string         `json:"toolCallId,omitempty"`
	ToolSuccess      *bool          `json:"toolSuccess,omitempty"`
	ExitCode         *int           `json:"exitCode,omitempty"`
	Diff             *NumberedDiff  `json:"diff,omitempty"`
	Artifact         *ArtifactRef   `json:"artifact,omitempty"`
	HistoricalParams map[string]any `json:"historicalParams,omitempty"`
	TSMs             int64          `json:"tsMs"`
}

func mapDSHInjectionSource(kind string) string {
	switch strings.ToLower(strings.TrimSpace(kind)) {
	case "user":
		return "user"
	case "system", "injected-context", "injected_context":
		return "system"
	case "hook":
		return "hook"
	case "skill":
		return "skill"
	case "plugin":
		return "plugin"
	default:
		return "unknown"
	}
}

// parseDSHBlocks parses a single DSH JSONL row into one or more v2 ReadingBlocks (P0-06):
//   - preserves injectionSource (user|system|hook|skill|plugin|unknown)
//   - preserves BOTH text AND tool-call blocks in the same assistant message
//   - preserves BOTH successful AND failed tool/result blocks with exitCode
func parseDSHBlocks(raw []byte, offset int64) []ReadingBlock {
	if len(raw) == 0 || len(raw) > 1<<20 {
		return nil
	}
	var ev struct {
		Type string          `json:"type"`
		Time int64           `json:"time"`
		Data json.RawMessage `json:"data"`
	}
	if json.Unmarshal(raw, &ev) != nil {
		return nil
	}
	itemID := fmt.Sprintf("off_%d", offset)
	ts := ev.Time

	switch ev.Type {
	case "user/message":
		var msg struct {
			Turn    *int `json:"turn"`
			Role    string
			Source  struct{ Kind string }
			Content []struct{ Type, Text string }
		}
		if json.Unmarshal(ev.Data, &msg) != nil || msg.Role != "user" {
			return nil
		}
		src := mapDSHInjectionSource(msg.Source.Kind)
		var parts []string
		for _, c := range msg.Content {
			if c.Type == "text" && strings.TrimSpace(c.Text) != "" {
				parts = append(parts, c.Text)
			}
		}
		text := strings.TrimSpace(strings.Join(parts, "\n"))
		if text == "" {
			return nil
		}
		role := "user"
		if src != "user" {
			role = "system"
		}
		turnID := ""
		if msg.Turn != nil {
			turnID = strconv.Itoa(*msg.Turn)
		}
		return []ReadingBlock{{
			BlockID:         itemID + ":0",
			ItemID:          itemID,
			TurnID:          turnID,
			Role:            role,
			InjectionSource: src,
			Kind:            "markdown",
			Closed:          true,
			Text:            clip(text, 24000),
			TSMs:            ts,
		}}

	case "assistant/message":
		var data struct {
			Turn    *int       `json:"turn"`
			Message dshMessage `json:"message"`
		}
		if json.Unmarshal(ev.Data, &data) != nil || data.Message.Role != "assistant" {
			return nil
		}
		turnID := ""
		if data.Turn != nil {
			turnID = strconv.Itoa(*data.Turn)
		}
		var histParams map[string]any
		if data.Message.Source.Model != "" {
			histParams = map[string]any{"model": brief(data.Message.Source.Model, 64)}
		}
		var blocks []ReadingBlock
		var textParts []string
		blockIdx := 0
		for _, c := range data.Message.Content {
			switch c.Type {
			case "text":
				if strings.TrimSpace(c.Text) != "" {
					textParts = append(textParts, c.Text)
				}
			case "tool-call":
				if len(textParts) > 0 {
					blocks = append(blocks, ReadingBlock{
						BlockID:          fmt.Sprintf("%s:%d", itemID, blockIdx),
						ItemID:           itemID,
						TurnID:           turnID,
						Role:             "assistant",
						Kind:             "markdown",
						Closed:           true,
						Text:             clip(strings.Join(textParts, "\n"), 24000),
						HistoricalParams: histParams,
						TSMs:             ts,
					})
					blockIdx++
					textParts = nil
				}
				callID := c.CallID
				if callID == "" {
					callID = c.ID
				}
				blocks = append(blocks, ReadingBlock{
					BlockID:    fmt.Sprintf("%s:%d", itemID, blockIdx),
					ItemID:     itemID,
					TurnID:     turnID,
					Role:       "tool",
					Kind:       "tool_call",
					Closed:     true,
					ToolName:   brief(c.Name, 80),
					ToolCallID: brief(callID, 128),
					TSMs:       ts,
				})
				blockIdx++
			}
		}
		if len(textParts) > 0 {
			blocks = append(blocks, ReadingBlock{
				BlockID:          fmt.Sprintf("%s:%d", itemID, blockIdx),
				ItemID:           itemID,
				TurnID:           turnID,
				Role:             "assistant",
				Kind:             "markdown",
				Closed:           true,
				Text:             clip(strings.Join(textParts, "\n"), 24000),
				HistoricalParams: histParams,
				TSMs:             ts,
			})
		}
		return blocks

	case "tool/result":
		var data struct {
			Turn     *int       `json:"turn"`
			ToolName string     `json:"name"`
			CallID   string     `json:"callId"`
			ExitCode *int       `json:"exitCode"`
			ExitAlt  *int       `json:"exit_code"`
			Message  dshMessage `json:"message"`
		}
		if json.Unmarshal(ev.Data, &data) != nil || data.Message.Role != "tool" {
			return nil
		}
		turnID := ""
		if data.Turn != nil {
			turnID = strconv.Itoa(*data.Turn)
		}
		success := !data.Message.IsError
		exitCode := data.ExitCode
		if exitCode == nil {
			exitCode = data.ExitAlt
		}
		if exitCode == nil {
			exitCode = data.Message.ExitCode
		}
		if exitCode == nil {
			exitCode = data.Message.ExitAlt
		}
		summary := "工具执行完成"
		if !success {
			summary = "工具执行失败"
		}
		if exitCode != nil {
			summary += fmt.Sprintf(" (exit %d)", *exitCode)
		}
		return []ReadingBlock{{
			BlockID:     itemID + ":0",
			ItemID:      itemID,
			TurnID:      turnID,
			Role:        "tool",
			Kind:        "tool_result",
			Closed:      true,
			Text:        summary,
			ToolName:    brief(data.ToolName, 80),
			ToolCallID:  brief(data.CallID, 128),
			ToolSuccess: &success,
			ExitCode:    exitCode,
			TSMs:        ts,
		}}
	}
	return nil
}

// parseV2Blocks converts a single JSONL row from any supported agent into ReadingBlocks.
func parseV2Blocks(raw []byte, kind string, offset int64) []ReadingBlock {
	if kind == "dsh" || kind == "dsh-zstd" {
		return parseDSHBlocks(raw, offset)
	}
	m, ok := parseMessage(raw, kind, offset, false)
	if !ok {
		return nil
	}
	itemID := fmt.Sprintf("off_%d", offset)
	var tsMs int64
	if tm, err := time.Parse(time.RFC3339Nano, m.Time); err == nil {
		tsMs = tm.UnixMilli()
	}
	role := "assistant"
	blockKind := "markdown"
	var exitCode *int
	var toolSuccess *bool
	switch m.Role {
	case "me":
		role = "user"
	case "agent":
		role = "assistant"
	case "activity":
		role = "tool"
		blockKind = "tool_result"
		var outcome struct {
			Payload struct {
				Exit    *int  `json:"exit_code"`
				Success *bool `json:"success"`
			} `json:"payload"`
		}
		if json.Unmarshal(raw, &outcome) == nil {
			exitCode = outcome.Payload.Exit
			toolSuccess = outcome.Payload.Success
		}
	}
	var histParams map[string]any
	if m.Model != "" {
		histParams = map[string]any{"model": m.Model}
	}
	return []ReadingBlock{{
		BlockID:          itemID + ":0",
		ItemID:           itemID,
		Role:             role,
		Kind:             blockKind,
		Closed:           true,
		Text:             m.Text,
		ToolSuccess:      toolSuccess,
		ExitCode:         exitCode,
		HistoricalParams: histParams,
		TSMs:             tsMs,
	}}
}
