package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

type Project struct {
	Name            string
	Root            string
	Logs            []string
	Preview         string
	SessionLinks    map[string]string
	Review          bool
	CodexMode       string
	CodexAutoReview bool
	DSHWeb          string
	AntigravityHook bool
	Artifacts       bool
	lastHook        map[string]time.Time
	receipts        map[string]Receipt
	work            map[string]*Work
	targets         map[string]Target
	key             string
	logs            []Log
	mu              sync.Mutex
	status          string
	question        string
	result          string
	seq             int
}
type Entry struct {
	Name string `json:"name"`
	Code string `json:"code"`
}

var notAllowed = errors.New("项目内没有这个可预览的文件")

func (p *Project) init(i int) error {
	root, e := filepath.Abs(p.Root)
	if e != nil || p.Root == "" || filepath.Dir(root) == root {
		return errors.New("请选择项目文件夹，不要选择整个磁盘")
	}
	info, e := os.Stat(root)
	if e != nil || !info.IsDir() {
		return errors.New("项目文件夹不存在")
	}
	p.Root = root
	if p.Name == "" {
		p.Name = filepath.Base(root)
	}
	if p.Preview != "" {
		u, e := url.Parse(p.Preview)
		if e != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil {
			return errors.New("预览只接受 HTTPS 地址")
		}
	}
	if p.DSHWeb != "" {
		u, e := url.Parse(p.DSHWeb)
		if e != nil || u.Scheme != "https" || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.ForceQuery {
			return errors.New("DSHWeb 只接受不含凭据和参数的 HTTPS 入口")
		}
	}
	p.key = strconv.Itoa(i)
	if p.CodexMode != "" && p.CodexMode != "read-only" && p.CodexMode != "workspace-write" {
		return errors.New("请检查 CodexMode")
	}
	p.lastHook = map[string]time.Time{}
	p.work = map[string]*Work{}
	p.targets = map[string]Target{}
	seen := map[string]bool{}
	for j, name := range p.Logs {
		if !strings.EqualFold(filepath.Ext(name), ".jsonl") && !strings.HasSuffix(strings.ToLower(name), ".jsonl.zstd") {
			return errors.New("请选择 JSONL 或 DSH 的 JSONL.ZSTD 记录")
		}
		abs, err := filepath.Abs(name)
		if err != nil {
			return err
		}
		if seen[strings.ToLower(abs)] {
			continue
		}
		seen[strings.ToLower(abs)] = true
		l := openLog(abs, fmt.Sprintf("%d-%d", i, j))
		p.logs = append(p.logs, l)
		t := p.identify(l)
		p.targets[l.key] = t
		if link := p.SessionLinks[t.ID]; link != "" {
			if t.ID == "" || !officialLink(l.agent, link) {
				return errors.New("SessionLinks 仅接受对应会话的官方 HTTPS 地址")
			}
		}
	}
	return nil
}
func officialLink(agent, link string) bool {
	u, e := url.Parse(link)
	if e != nil || u.Scheme != "https" || u.User != nil || u.Port() != "" || u.RawQuery != "" || u.Fragment != "" || u.Path == "" || u.Path == "/" {
		return false
	}
	return agent == "Codex" && u.Host == "chatgpt.com" || agent == "Antigravity" && u.Host == "antigravity.google.com"
}
func safe(name string) bool {
	if !filepath.IsLocal(name) || strings.ContainsAny(name, "\\:\r\n") || filepath.ToSlash(filepath.Clean(name)) != name {
		return false
	}
	s := strings.ToLower(name)
	for _, seg := range strings.Split(s, "/") {
		if strings.HasPrefix(seg, ".") || strings.HasSuffix(seg, ".") || strings.HasSuffix(seg, " ") || seg == "" || seg == "node_modules" {
			return false
		}
	}
	for _, deny := range []string{"credential", "password", "secret", "id_rsa", "id_ed25519", "token.", "private_key", "keystore", ".jks", ".pem", ".key", ".p12", ".pfx", ".crt", ".env"} {
		if strings.Contains(s, deny) {
			return false
		}
	}
	return true
}

type capped struct {
	buf   bytes.Buffer
	limit int
	over  bool
}

func (c *capped) Write(b []byte) (int, error) {
	n := min(len(b), c.limit-c.buf.Len())
	if n < len(b) {
		c.over = true
	}
	c.buf.Write(b[:n])
	return len(b), nil
}
func (p *Project) git(args ...string) ([]byte, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	a := []string{"--no-optional-locks", "--literal-pathspecs", "-c", "core.fsmonitor=false", "-c", "color.ui=false", "-c", "core.quotePath=false", "-c", "diff.renames=false"}
	cmd := exec.CommandContext(ctx, "git", append(a, args...)...)
	cmd.Dir = p.Root
	c := &capped{limit: 8 << 20}
	cmd.Stdout = c
	if e := cmd.Run(); e != nil {
		return nil, errors.New("请在电脑选择 Git 仓库根目录，检查 Git 安装和仓库访问权限")
	}
	if c.over {
		return nil, errors.New("仓库输出超过 8 MiB，请缩小项目范围")
	}
	return c.buf.Bytes(), nil
}
func (p *Project) files() ([]Entry, error) {
	prefix, e := p.git("rev-parse", "--show-prefix")
	if e != nil || len(bytes.TrimSpace(prefix)) > 0 {
		return nil, errors.New("请打开 Git 仓库根目录")
	}
	names, e := p.git("ls-files", "-z", "--cached")
	if e != nil {
		return nil, e
	}
	stats, e := p.git("status", "-z", "--porcelain=v1", "--untracked-files=no", "--no-renames")
	if e != nil {
		return nil, e
	}
	changes := map[string]string{}
	for _, z := range bytes.Split(stats, []byte{0}) {
		if len(z) > 3 {
			changes[string(z[3:])] = strings.TrimSpace(string(z[:2]))
		}
	}
	list := []Entry{}
	for _, a := range bytes.Split(names, []byte{0}) {
		if len(a) > 0 && utf8.Valid(a) && safe(string(a)) {
			list = append(list, Entry{string(a), changes[string(a)]})
		}
	}
	sort.SliceStable(list, func(i, j int) bool { return list[i].Code != "" && list[j].Code == "" })
	return list, nil
}
func (p *Project) readFile(name string, diff bool) (string, error) {
	if !safe(name) {
		return "", notAllowed
	}
	check, e := p.git("ls-files", "-z", "--error-unmatch", "--", name)
	if e != nil || string(check) != name+"\x00" {
		return "", notAllowed
	}
	if diff {
		args := []string{"diff", "--no-ext-diff", "--no-textconv", "--no-color", "--", name}
		cur, e := p.git(args...)
		if e != nil {
			return "", e
		}
		stage, e := p.git("diff", "--no-ext-diff", "--no-textconv", "--no-color", "--cached", "--", name)
		if e != nil {
			return "", e
		}
		var s string
		if len(stage) > 0 {
			s = "已暂存\n" + string(stage) + "\n"
		}
		if len(cur) > 0 {
			s += "工作区\n" + string(cur)
		}
		if s == "" {
			s = "没有未提交改动"
		}
		return clip(strings.ToValidUTF8(s, "�"), 96<<10), nil
	}
	dir, e := os.OpenRoot(p.Root)
	if e != nil {
		return "", notAllowed
	}
	defer dir.Close()
	path := ""
	for _, seg := range strings.Split(name, "/") {
		path = filepath.Join(path, seg)
		fi, er := dir.Lstat(path)
		if er != nil || fi.Mode()&os.ModeSymlink != 0 {
			return "", notAllowed
		}
	}
	f, e := dir.Open(name)
	if e != nil {
		return "", notAllowed
	}
	defer f.Close()
	fi, e := f.Stat()
	if e != nil || !fi.Mode().IsRegular() {
		return "", notAllowed
	}
	b, e := io.ReadAll(io.LimitReader(f, (96<<10)+5))
	if e != nil {
		return "", notAllowed
	}
	if len(b) > 96<<10 {
		for len(b) > 96<<10 && !utf8.Valid(b) {
			b = b[:len(b)-1]
		}
	}
	if !utf8.Valid(b) || bytes.IndexByte(b, 0) >= 0 {
		return "", errors.New("二进制或非 UTF-8 文件，请用桌面打开")
	}
	return clip(string(b), 96<<10), nil
}

// Optional, human-enabled, repository-scoped review. No caller-supplied executable or CLI arguments.
func (p *Project) ask(question string) error {
	if !p.Review {
		return errors.New("这台电脑未开启 Codex 只读提问")
	}
	if len(question) > 6000 || strings.TrimSpace(question) == "" {
		return errors.New("请输入简短的项目问题")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.status == "running" {
		return errors.New("当前项目已有提问在处理")
	}
	for _, j := range p.work {
		if j.State == "running" || j.State == "approval" {
			return errors.New("已有会话在运行")
		}
	}
	p.question = question
	p.status = "running"
	p.result = ""
	p.seq++
	go func() {
		codexBin, ok := resolveCodexBinary()
		if !ok {
			p.mu.Lock()
			p.status = "error"
			p.result = "电脑找不到 Codex CLI（请检查 PATH 或 WindowsApps 安装）。"
			p.seq++
			p.mu.Unlock()
			return
		}
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Minute)
		defer cancel()
		cmd := exec.CommandContext(ctx, codexBin, "exec", "--ephemeral", "--sandbox", "read-only", "--json", "-C", p.Root, "-")
		cmd.Dir = p.Root
		cmd.Stdin = strings.NewReader(question)
		out := &capped{limit: 6 << 20}
		cmd.Stdout = out
		err := cmd.Run()
		var result string
		for row := range bytes.Lines(out.buf.Bytes()) {
			var ev struct {
				Type string
				Item struct{ Type, Text string }
			}
			if json.Unmarshal(row, &ev) == nil && ev.Type == "item.completed" && ev.Item.Type == "agent_message" {
				result = ev.Item.Text
			}
		}
		p.mu.Lock()
		defer p.mu.Unlock()
		if err != nil || result == "" {
			p.status = "error"
			p.result = "未获得回答。请在电脑检查 Codex CLI 登录、版本、仓库信任及网络。"
		} else {
			p.status = "done"
			p.result = clip(result, 16000)
		}
		p.seq++
	}()
	return nil
}

// Repository snapshot, not attributed to any individual turn. Only list names admitted by files().
func (p *Project) changes() (object, error) {
	entries, e := p.files()
	if e != nil {
		return nil, e
	}
	matched := map[string]bool{}
	for _, entry := range entries {
		if entry.Code != "" {
			matched[entry.Name] = true
		}
	}
	branch, _ := p.git("branch", "--show-current")
	out := object{"branch": brief(string(branch), 80)}
	for _, part := range []string{"unstaged", "staged"} {
		args := []string{"diff", "--numstat", "-z", "--no-ext-diff", "--no-textconv", "--no-renames"}
		if part == "staged" {
			args = append(args, "--cached")
		}
		data, e := p.git(args...)
		if e != nil {
			return nil, e
		}
		rows := []object{}
		plus, minus, count := 0, 0, 0
		for row := range bytes.SplitSeq(data, []byte{0}) {
			v := strings.SplitN(string(row), "\t", 3)
			if len(v) != 3 || !matched[v[2]] {
				continue
			}
			a, _ := strconv.Atoi(v[0])
			d, _ := strconv.Atoi(v[1])
			plus += a
			minus += d
			count++
			if len(rows) < 200 {
				rows = append(rows, object{"name": v[2], "plus": a, "minus": d, "binary": v[0] == "-"})
			}
		}
		out[part] = object{"plus": plus, "minus": minus, "count": count, "files": rows}
	}
	return out, nil
}
