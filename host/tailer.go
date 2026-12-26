package main

import (
	"bufio"
	"bytes"
	"io"
	"os"
	"strconv"
)

// HistoryPageResponse matches protocol/v2/schema.json#/$defs/HistoryPageResponse.
type HistoryPageResponse struct {
	MachineID        string         `json:"machineId"`
	Agent            string         `json:"agent"`
	SessionID        string         `json:"sessionId"`
	Blocks           []ReadingBlock `json:"blocks"`
	NextBeforeOffset string         `json:"nextBeforeOffset"`
	HasMore          bool           `json:"hasMore"`
	Truncated        bool           `json:"truncated"`
}

// completeLFWatermark returns the highest byte offset H <= size that ends on a complete LF line
// (or size itself when the final byte is '\n'). This guarantees [0, H) never splits a UTF-8 row (P0-05).
func completeLFWatermark(src io.ReaderAt, size int64) int64 {
	if size <= 0 {
		return 0
	}
	tailLen := min(size, int64(64<<10))
	buf := make([]byte, tailLen)
	n, err := src.ReadAt(buf, size-tailLen)
	if n == 0 || (err != nil && err != io.EOF) {
		return size
	}
	buf = buf[:n]
	if buf[len(buf)-1] == '\n' {
		return size
	}
	if idx := bytes.LastIndexByte(buf, '\n'); idx >= 0 {
		return (size - tailLen) + int64(idx+1)
	}
	// If the entire tail window has no newline and is the whole file, check if it's a single complete JSON line.
	if tailLen == size && len(bytes.TrimSpace(buf)) > 0 {
		return size
	}
	return size - tailLen
}

// readV2History reads structured ReadingBlocks backward strictly over [0, before)
// using UTF-8 byte offsets (never mixing with SSE seq or UTF-16 indices, P0-05).
func (l Log) readV2History(machineID, agent, sessionID string, before int64, limit int) (HistoryPageResponse, int64, error) {
	if limit <= 0 || limit > 128 {
		limit = 32
	}
	out := HistoryPageResponse{
		MachineID:        machineID,
		Agent:            agent,
		SessionID:        sessionID,
		Blocks:           []ReadingBlock{},
		NextBeforeOffset: "0",
	}
	f, err := os.Open(l.path)
	if err != nil {
		return out, 0, err
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return out, 0, err
	}
	src, size, err := l.source(f, fi)
	if err != nil {
		return out, 0, err
	}
	watermarkH := completeLFWatermark(src, size)
	if before < 0 || before > watermarkH {
		before = watermarkH
	}
	if before == 0 {
		return out, watermarkH, nil
	}

	floor := max(int64(0), before-maxScan)
	pos := before
	boundary := before
	var suffix []byte
	buf := make([]byte, chunkSize)
	collected := make([][]ReadingBlock, 0, limit)
	collectedCount := 0
	var earliestOffset int64 = before

	for pos > floor && collectedCount < limit {
		n := int(min(int64(chunkSize), pos-floor))
		pos -= int64(n)
		if _, err = src.ReadAt(buf[:n], pos); err != nil && err != io.EOF {
			return out, watermarkH, err
		}
		part := buf[:n]
		end := len(part)
		for {
			idx := bytes.LastIndexByte(part[:end], '\n')
			if idx < 0 && pos > 0 {
				if len(suffix) <= 1<<20 {
					suffix = append(append(make([]byte, 0, end+len(suffix)), part[:end]...), suffix...)
				} else {
					out.Truncated = true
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
			if blocks := parseV2Blocks(raw, l.format, off); len(blocks) > 0 {
				if collectedCount+len(blocks) > limit && collectedCount > 0 {
					out.HasMore = true
					goto finish
				}
				collected = append(collected, blocks)
				collectedCount += len(blocks)
				earliestOffset = off
				if collectedCount >= limit {
					if off > 0 {
						out.HasMore = true
					}
					goto finish
				}
			}
			if idx < 0 {
				break
			}
			end = idx
		}
	}
	if floor > 0 {
		out.HasMore = true
	}

finish:
	for i := len(collected) - 1; i >= 0; i-- {
		out.Blocks = append(out.Blocks, collected[i]...)
	}
	if len(out.Blocks) > 0 {
		out.NextBeforeOffset = strconv.FormatInt(earliestOffset, 10)
	} else if floor > 0 {
		nextOff := floor
		if boundary < before && boundary-floor <= 1<<20 {
			nextOff = boundary
		}
		out.NextBeforeOffset = strconv.FormatInt(nextOff, 10)
	}
	return out, watermarkH, nil
}

// tailSessionDelta reads complete LF lines appended after prevOffset and returns
// the newly parsed ReadingBlocks plus the new complete-LF watermark offset.
func (l Log) tailSessionDelta(prevOffset int64) ([]ReadingBlock, int64, error) {
	f, err := os.Open(l.path)
	if err != nil {
		return nil, prevOffset, err
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return nil, prevOffset, err
	}
	src, size, err := l.source(f, fi)
	if err != nil {
		return nil, prevOffset, err
	}
	wm := completeLFWatermark(src, size)
	if wm <= prevOffset {
		return nil, wm, nil
	}
	r := bufio.NewReaderSize(io.NewSectionReader(src, prevOffset, wm-prevOffset), chunkSize)
	pos := prevOffset
	var blocks []ReadingBlock
	for pos < wm {
		line, err := r.ReadBytes('\n')
		if len(line) == 0 {
			break
		}
		if line[len(line)-1] != '\n' {
			// Incomplete trailing line: stop before it.
			break
		}
		raw := bytes.TrimSuffix(line, []byte("\n"))
		blocks = append(blocks, parseV2Blocks(raw, l.format, pos)...)
		pos += int64(len(line))
		if err != nil {
			break
		}
	}
	return blocks, pos, nil
}
