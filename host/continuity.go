package main

import (
	"bufio"
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"
	"time"
)

// Bind the slot to its original file AND the immutable start of its first record.
// File replacement or truncation must never turn an existing phone view into a different conversation.
var fileInstance = func(*os.File) string { return "" }

type origin struct {
	instance string
	file     os.FileInfo
	prefix   string
	header   string
	length   int
}

func fingerprint(b []byte) string { return fmt.Sprintf("%x", sha256.Sum256(b))[:24] }
func bind(path string) origin {
	f, e := os.Open(path)
	if e != nil {
		return origin{}
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return origin{}
	}
	b := make([]byte, 4096)
	n, _ := f.Read(b)
	b = b[:n]
	if i := bytes.IndexByte(b, '\n'); i >= 0 {
		b = b[:i+1]
	}
	return origin{instance: fileInstance(f), file: fi, prefix: fingerprint(b), length: len(b)}
}

// Check the open handle, not just the path or a cached size/time pair.
func (l Log) matches(f *os.File, fi os.FileInfo) bool {
	if l.origin.file == nil || !os.SameFile(l.origin.file, fi) || fi.Size() < l.origin.file.Size() {
		return false
	}
	b := make([]byte, l.origin.length)
	if _, e := f.ReadAt(b, 0); e != nil {
		return false
	}
	return fingerprint(b) == l.origin.prefix
}
func (l Log) current() (os.FileInfo, bool) {
	f, e := os.Open(l.path)
	if e != nil {
		return nil, false
	}
	defer f.Close()
	fi, e := f.Stat()
	return fi, e == nil && l.matches(f, fi)
}
func (l Log) valid() bool { _, ok := l.current(); return ok }
func (p *Project) identity(l Log) string {
	prefix := l.origin.prefix
	if l.origin.header != "" {
		prefix = l.origin.header
	}
	return fingerprint([]byte(p.Root + "\n" + l.agent + "\n" + l.path + "\n" + p.targets[l.key].ID + "\n" + prefix + "\n" + l.origin.instance))
}

// Resume at an actual visible message, not an ordinal in a changing page.
// Read forwards from that boundary; earlier messages still use the reverse byte cursor.
func (l Log) forward(offset int64, proof string) (Page, error) {
	var out Page
	if offset < 0 || proof == "" {
		return out, notAllowed
	}
	f, e := os.Open(l.path)
	if e != nil {
		return out, e
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil {
		return out, e
	}
	reader, size, e := l.source(f, fi)
	if e != nil || offset >= size {
		return out, notAllowed
	}
	if offset > 0 {
		var sep [1]byte
		if _, e = reader.ReadAt(sep[:], offset-1); e != nil || sep[0] != '\n' {
			return out, notAllowed
		}
	}
	out = Page{Before: offset, More: offset > 0, Rev: revision(fi), List: []Message{}}
	pos := offset
	// A tool output can span many MiB. Skip oversized rows in chunks, and
	// never return a later page with only the already-visible anchor.
	r := bufio.NewReaderSize(io.NewSectionReader(reader, offset, size-offset), chunkSize)
	row := make([]byte, 0, 4096)
	for pos < size {
		row = row[:0]
		start := pos
		for {
			part, err := r.ReadSlice('\n')
			pos += int64(len(part))
			if pos-start <= (1<<20)+1 {
				row = append(row, part...)
			}
			if err == bufio.ErrBufferFull {
				continue
			}
			if err != nil && err != io.EOF {
				return Page{}, err
			}
			break
		}
		if pos == start {
			return Page{}, io.ErrUnexpectedEOF
		}
		if pos-start > (1<<20)+1 {
			if start == offset {
				return Page{}, notAllowed
			}
			continue
		}
		msg, ok := parseRow(bytes.TrimSuffix(row, []byte("\n")), l.format, start)
		if start == offset && (!ok || msg.Mark != proof) {
			return Page{}, notAllowed
		}
		if ok {
			if len(out.List) == pageSize {
				out.Later = true
				break
			}
			out.List = append(out.List, msg)
		}
	}
	if len(out.List) == 0 {
		return Page{}, notAllowed
	}
	return out, nil
}

type Receipt struct {
	key      string
	accepted int64
}

func (p *Project) record(l Log, nonce string) {
	if p.receipts == nil {
		p.receipts = make(map[string]Receipt)
	}
	p.receipts[nonce] = Receipt{l.key, time.Now().UnixMilli()}
}
func (p *Project) receipt(l Log, nonce string) object {
	p.mu.Lock()
	defer p.mu.Unlock()
	v, ok := p.receipts[nonce]
	if !ok || v.key != l.key {
		return object{"accepted": false}
	}
	return object{"accepted": true, "nonce": nonce, "at": v.accepted, "identity": p.identity(l)}
}

type Bookmark struct {
	Key      string `json:"key"`
	Identity string `json:"identity"`
	Mark     string `json:"mark"`
	Offset   int64  `json:"offset"`
	Created  int64  `json:"created"`
	Summary  string `json:"summary"`
}

// Explicit desktop handoff. No synthetic clicks or assumptions about another app's viewport.
func (h *Host) handoff(args []string) error {
	h.busy.Lock()
	defer h.busy.Unlock()
	if len(args) == 1 && args[0] == "0" {
		h.mark = nil
		return nil
	}
	if len(args) < 1 || len(args) > 2 {
		return errors.New("H 会话序号 [倒数第几问]，例如 H 1 2。H 0 取消")
	}
	index, _ := strconv.Atoi(args[0])
	nth := 1
	if len(args) == 2 {
		nth, _ = strconv.Atoi(args[1])
	}
	if index < 1 || nth < 1 || nth > 128 {
		return errors.New("请核对会话序号与提问序号")
	}
	slot := ""
	if h.lib != nil {
		if index > len(h.slots) {
			return errors.New("请先输入 H 核对自动会话编号")
		}
		slot = h.slots[index-1]
	}
	for _, p := range h.allProjects() {
		for _, l := range p.logs {
			index--
			if slot != "" && slot != p.identity(l) || slot == "" && index != 0 {
				continue
			}
			if !l.valid() {
				return notAllowed
			}
			before := int64(-1)
			for pages := 0; pages < 32; pages++ {
				pg, e := l.page(before, 256)
				if e != nil {
					return e
				}
				for i := len(pg.List) - 1; i >= 0; i-- {
					m := pg.List[i]
					if m.Role != "me" {
						continue
					}
					nth--
					if nth == 0 {
						h.mark = &Bookmark{l.key, p.identity(l), m.Mark, m.ID, time.Now().UnixMilli(), brief(m.Text, 60)}
						return nil
					}
				}
				if !pg.More || pg.Before <= 0 || (before >= 0 && pg.Before >= before) {
					break
				}
				before = pg.Before
			}
			return errors.New("近期记录里没有找到这个提问")
		}
	}
	return errors.New("没有这个会话序号")
}
func (p *Project) ref(l Log) string {
	id := p.targets[l.key].ID
	if len(id) > 12 {
		return id[:8] + "…" + id[len(id)-4:]
	}
	return "本地 " + p.identity(l)[:6]
}
func (h *Host) showSlots() {
	h.busy.Lock()
	defer h.busy.Unlock()
	h.slots = nil
	i := 0
	for _, p := range h.allProjects() {
		for _, l := range p.logs {
			i++
			title := "记录已变更"
			h.slots = append(h.slots, p.identity(l))
			if h.lib != nil && strings.HasPrefix(l.key, "a-") {
				if item := h.lib.current.Load().byKey[l.key]; item != nil && item.project != nil {
					title = "[" + p.ref(l) + "] " + fmt.Sprint(item.data["thread"].(object)["title"])
				}
			} else if l.valid() {
				title = "[" + p.ref(l) + "] " + fmt.Sprint(l.card()["title"])
			}
			fmt.Printf("%d  %s / %s  %s\n", i, p.Name, l.agent, strings.Map(func(r rune) rune {
				if r < 32 {
					return ' '
				}
				return r
			}, title))
		}
	}
}
