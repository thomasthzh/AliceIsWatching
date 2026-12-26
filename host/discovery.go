package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Providers own their directory grammar. Never walk a project, the whole profile,
// a network path, extension stores, or a tree reached through a junction.
type locations struct {
	home       string
	codex, dsh []string
	gemini     string
}

func localRoots() locations {
	home, e := os.UserHomeDir()
	if e != nil || !filepath.IsAbs(home) {
		return locations{}
	}
	expand := func(s string) string {
		s = strings.TrimSpace(s)
		if s == "" {
			return ""
		}
		if strings.HasPrefix(s, "~/") || strings.HasPrefix(s, "~\\") {
			s = filepath.Join(home, s[2:])
		}
		p, err := filepath.Abs(s)
		if err != nil {
			return ""
		}
		return p
	}
	return locations{
		home: home, gemini: filepath.Join(home, ".gemini"),
		codex: []string{expand(os.Getenv("CODEX_HOME")), filepath.Join(home, ".codex")},
		dsh: []string{expand(os.Getenv("DSH_HOME")), filepath.Join(home, ".dsh"),
			filepath.Join(home, "DSH-Portable-Isolated", "DSH-Portable", ".dsh", "isolated", "home")},
	}
}

type candidate struct {
	path, key, agent, source, format, rev string
	stamp                                 int64
}
type inventory struct {
	files    []candidate
	counts   map[string]int
	detected map[string]bool
	skipped  int
	seen     map[string]bool
}

func canonical(s string) string { return strings.ToLower(filepath.Clean(s)) }
func plainTree(s string) bool {
	if !filepath.IsAbs(s) || strings.HasPrefix(filepath.ToSlash(s), "//") {
		return false
	}
	for d := filepath.Clean(s); d != filepath.Dir(d); d = filepath.Dir(d) {
		info, e := os.Lstat(d)
		if e != nil || !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
			return false
		}
	}
	return true
}
func (inv *inventory) entries(path string) []os.DirEntry {
	items, e := os.ReadDir(path)
	if e != nil && !os.IsNotExist(e) {
		inv.skipped++
	}
	return items
}
func (inv *inventory) add(path, agent, source, format string, info os.FileInfo) {
	if info == nil || !info.Mode().IsRegular() || info.Size() == 0 {
		return
	}
	name := canonical(path)
	if inv.seen[name] {
		return
	}
	inv.seen[name] = true
	inv.counts[agent]++
	inv.files = append(inv.files, candidate{path, "a-" + fingerprint([]byte(name)), agent, source, format, revision(info), info.ModTime().UnixMilli()})
}
func folder(entry os.DirEntry) bool { return entry.IsDir() && entry.Type()&os.ModeSymlink == 0 }

var datePiece = regexp.MustCompile("^(?:[0-9]{4}|[0-9]{2})$")

func (inv *inventory) codexDir(dir, source string, depth int) {
	for _, f := range inv.entries(dir) {
		path := filepath.Join(dir, f.Name())
		if folder(f) && depth < 3 && datePiece.MatchString(f.Name()) {
			inv.codexDir(path, source, depth+1)
			continue
		}
		name := strings.ToLower(f.Name())
		if !strings.HasPrefix(name, "rollout-") || !strings.HasSuffix(name, ".jsonl") || !f.Type().IsRegular() {
			continue
		}
		fi, e := f.Info()
		if e != nil {
			inv.skipped++
			continue
		}
		inv.add(path, "Codex", source, "event", fi)
	}
}

var generation = regexp.MustCompile("^session(?:[.]v([1-9][0-9]*))?[.]jsonl([.]zstd)?$")

func (inv *inventory) dshDir(root, source string) {
	for _, bucket := range inv.entries(root) {
		if !folder(bucket) {
			continue
		}
		dir := filepath.Join(root, bucket.Name())
		for _, session := range inv.entries(dir) {
			if !folder(session) {
				continue
			}
			base := filepath.Join(dir, session.Name())
			best := -1
			var info os.FileInfo
			kind := ""
			for _, entry := range inv.entries(base) {
				m := generation.FindStringSubmatch(entry.Name())
				if m == nil || !entry.Type().IsRegular() {
					continue
				}
				n := 0
				if m[1] != "" {
					v, e := strconv.Atoi(m[1])
					if e != nil {
						continue
					}
					n = v
				}
				if n < best || n == best && m[2] == "" {
					continue
				}
				fi, e := entry.Info()
				if e != nil || fi.Size() == 0 {
					continue
				}
				best = n
				info = fi
				kind = "dsh"
				if m[2] != "" {
					kind = "dsh-zstd"
				}
			}
			if info != nil {
				inv.add(filepath.Join(base, info.Name()), "DSH", source, kind, info)
			}
		}
	}
}
func discover(loc locations, fixed []*Project) inventory {
	inv := inventory{counts: map[string]int{"Codex": 0, "Antigravity": 0, "DSH": 0}, detected: map[string]bool{}, seen: map[string]bool{}}
	if loc.home == "" {
		return inv
	}
	for _, p := range fixed {
		for _, l := range p.logs {
			inv.seen[canonical(l.path)] = true
		}
	}
	programs := filepath.Join(os.Getenv("LOCALAPPDATA"), "Programs")
	if _, ok := resolveCodexBinary(); ok {
		inv.detected["Codex"] = true
	}
	for agent, exe := range map[string]string{"Antigravity": "agy", "DSH": "dsh"} {
		if _, e := exec.LookPath(exe); e == nil {
			inv.detected[agent] = true
		}
	}
	for agent, file := range map[string]string{"DSH": "DeepSeek Harness/DeepSeek Harness.exe", "Antigravity": "antigravity/Antigravity.exe"} {
		if info, e := os.Stat(filepath.Join(programs, file)); e == nil && info.Mode().IsRegular() {
			inv.detected[agent] = true
		}
	}
	seenDir := map[string]bool{}
	root := func(s, agent string) bool {
		if s == "" || seenDir[canonical(s)] || !plainTree(s) {
			return false
		}
		seenDir[canonical(s)] = true
		inv.detected[agent] = true
		return true
	}
	for _, dir := range loc.codex {
		if dir == "" {
			continue
		}
		for _, name := range []string{"sessions", "archived_sessions"} {
			path := filepath.Join(dir, name)
			if root(path, "Codex") {
				label := "Codex"
				if name == "archived_sessions" {
					label += " · 归档"
				}
				inv.codexDir(path, label, 0)
			}
		}
	}
	for _, app := range []struct{ dir, name string }{{"antigravity", "Antigravity App"}, {"antigravity-ide", "Antigravity IDE"}, {"antigravity-cli", "Antigravity CLI"}} {
		brain := filepath.Join(loc.gemini, app.dir, "brain")
		if !root(brain, "Antigravity") {
			continue
		}
		for _, folderEntry := range inv.entries(brain) {
			if !folder(folderEntry) || !uuid.MatchString(folderEntry.Name()) {
				continue
			}
			dir := filepath.Join(brain, folderEntry.Name(), ".system_generated", "logs")
			if !plainTree(dir) {
				continue
			}
			path := filepath.Join(dir, "transcript.jsonl")
			if fi, e := os.Lstat(path); e == nil {
				// Documents can appear after the last transcript event.
				n := len(inv.files)
				inv.add(path, "Antigravity", app.name, "ag", fi)
				if len(inv.files) > n {
					for _, name := range artifacts {
						if validArtifact(Log{path: path, agent: "Antigravity"}, name) {
							inv.files[n].rev += ":" + name
						}
					}
				}
			} else if !os.IsNotExist(e) {
				inv.skipped++
			}
		}
	}
	for i, dir := range loc.dsh {
		if dir == "" {
			continue
		}
		path := filepath.Join(dir, "sessions")
		if root(path, "DSH") {
			name := "DeepSeek Harness"
			if i == 2 {
				name += " · 隔离版"
			}
			inv.dshDir(path, name)
		}
	}
	sort.Slice(inv.files, func(i, j int) bool {
		a, b := inv.files[i], inv.files[j]
		if a.stamp == b.stamp {
			return a.key < b.key
		}
		return a.stamp > b.stamp
	})
	return inv
}
func (inv inventory) print() {
	for _, agent := range []string{"Codex", "Antigravity", "DSH"} {
		status := "未识别"
		if inv.detected[agent] {
			status = "已识别"
		}
		fmt.Printf("  %s  %s  ·  %d 条历史记录\n", agent, status, inv.counts[agent])
	}
	fmt.Printf("  自动发现合计 %d 条  ·  目录异常 %d\n", len(inv.files), inv.skipped)
}
func (h *Host) scanLoop(loc locations, stop <-chan struct{}) {
	for {
		h.lib.scan(loc, h.projects)
		select {
		case <-stop:
			return
		case <-time.After(6 * time.Second):
		case <-h.lib.wake:
		}
	}
}
