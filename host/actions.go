package main

import (
	"bufio"
	"bytes"
	"context"

	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

type object = map[string]any
type Target struct{ ID, Source, Kind, Scope string }
type Work struct {
	Selected    *Controls     `json:"selected,omitempty"`
	Started     bool          `json:"started,omitempty"`
	ActiveModel string        `json:"activeModel,omitempty"`
	Deadline    int64         `json:"deadline,omitempty"`
	Nonce       string        `json:"nonce"`
	Plan        string        `json:"plan,omitempty"`
	Stop        chan struct{} `json:"-"`
	Stoppable   bool          `json:"stoppable,omitempty"`
	State       string        `json:"state"`
	Note        string        `json:"note"`
	Text        string        `json:"text,omitempty"`
	Created     time.Time     `json:"-"`
	Request     string        `json:"request,omitempty"`
	Review      string        `json:"review,omitempty"`
	Answer      chan string   `json:"-"`
	OnDelta     func(itemID, delta string) `json:"-"`
}

var uuid = regexp.MustCompile(`(?i)^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$`)

func same(a, b string) bool {
	if !filepath.IsAbs(a) || !filepath.IsAbs(b) {
		return false
	}
	x, e := filepath.EvalSymlinks(a)
	if e != nil {
		return false
	}
	y, e := filepath.EvalSymlinks(b)
	if e != nil {
		return false
	}
	if strings.EqualFold(filepath.Clean(x), filepath.Clean(y)) {
		return true
	}
	first, err := os.Stat(x)
	if err != nil {
		return false
	}
	second, err := os.Stat(y)
	return err == nil && os.SameFile(first, second)
}
func codexOwner(path string) (id, cwd string) {
	f, e := os.Open(path)
	if e != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(io.LimitReader(f, 2<<20))
	sc.Buffer(nil, 2<<20)
	if !sc.Scan() {
		return
	}
	var meta struct {
		Type    string
		Payload struct{ ID, Cwd string }
	}
	if json.Unmarshal(sc.Bytes(), &meta) == nil && meta.Type == "session_meta" && uuid.MatchString(meta.Payload.ID) {
		return meta.Payload.ID, meta.Payload.Cwd
	}
	return
}
func agID(path string) string {
	if !strings.EqualFold(filepath.Base(path), "transcript.jsonl") {
		return ""
	}
	root := filepath.Dir(filepath.Dir(filepath.Dir(path)))
	if uuid.MatchString(filepath.Base(root)) && strings.EqualFold(filepath.Join(root, ".system_generated", "logs", "transcript.jsonl"), filepath.Clean(path)) {
		return filepath.Base(root)
	}
	return ""
}
func (p *Project) identify(l Log) Target {
	if l.agent == "DSH" {
		return Target{Kind: "open", Source: "DeepSeek Harness"}
	}
	if l.agent == "Antigravity" {
		t := Target{ID: agID(l.path), Kind: "open", Source: "Antigravity App"}
		path := strings.ToLower(filepath.ToSlash(l.path))
		if strings.Contains(path, "/antigravity-cli/") {
			t.Source = "Antigravity CLI"
		}
		if strings.Contains(path, "/antigravity-ide/") {
			t.Source = "Antigravity IDE"
		}
		if t.ID != "" && p.AntigravityHook {
			t.Kind = "queue"
		}
		return t
	}
	t := Target{Kind: "open", Source: "Codex"}
	if id, root := codexOwner(l.path); id != "" && same(root, p.Root) {
		t.ID = id
		if p.CodexMode == "read-only" || p.CodexMode == "workspace-write" {
			t.Kind = "resume"
			t.Scope = p.CodexMode
		}
	}
	return t
}
func (p *Project) decorate(l Log, o object) object {
	x := object{}
	for k, v := range o {
		x[k] = v
	}
	t := p.targets[l.key]
	x["source"] = t.Source
	x["mode"] = t.Kind
	x["scope"] = t.Scope
	if t.Kind == "resume" {
		x["controls"] = true
		x["autoReview"] = p.CodexAutoReview && t.Scope == "workspace-write"
	}
	if l.agent == "DSH" && p.DSHWeb != "" {
		x["dshWeb"] = p.DSHWeb
	}
	x["identity"] = p.identity(l)
	x["ref"] = p.ref(l)
	if len(t.ID) > 7 {
		if link := p.SessionLinks[t.ID]; link != "" && officialLink(l.agent, link) {
			x["sessionLink"] = link
		}
	}
	if l.agent == "Antigravity" && p.Artifacts && t.ID != "" {
		a := []string{}
		for _, s := range artifacts {
			if validArtifact(l, s) {
				a = append(a, s)
			}
		}
		x["artifacts"] = a
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if ts := p.lastHook[l.key]; !ts.IsZero() {
		x["hookAt"] = ts.UnixMilli()
	}
	if w := p.work[l.key]; w != nil {
		if w.State == "pending" && time.Since(w.Created) > 10*time.Minute {
			w.State = "expired"
			w.Note = "已过期，未投递"
		}
		copy := *w
		if copy.State != "approval" && copy.State != "pending" {
			copy.Deadline = 0
		}
		x["work"] = copy
	}
	return x
}

var artifacts = []string{"task.md", "implementation_plan.md", "walkthrough.md"}

func validArtifact(l Log, name string) bool {
	if l.agent != "Antigravity" || agID(l.path) == "" {
		return false
	}
	for _, s := range artifacts {
		if s == name {
			f, e := os.Lstat(filepath.Join(filepath.Dir(filepath.Dir(filepath.Dir(l.path))), s))
			return e == nil && f.Mode().IsRegular() && f.Size() <= 256<<10
		}
	}
	return false
}
func artifact(l Log, name string) (string, error) {
	if !validArtifact(l, name) {
		return "", notAllowed
	}
	root := filepath.Dir(filepath.Dir(filepath.Dir(l.path)))
	b, e := os.ReadFile(filepath.Join(root, name))
	if e != nil || len(b) > 256<<10 {
		return "", notAllowed
	}
	return clip(strings.ToValidUTF8(string(b), "�"), 96<<10), nil
}

type Send struct {
	Text, Action, Rev, Request, Identity, Nonce string
	Codex                                       *Controls
}

func (p *Project) follow(l Log, b Send) error {
	t := p.targets[l.key]
	p.mu.Lock()
	defer p.mu.Unlock()
	if t.ID == "" || t.Kind == "open" {
		return errors.New("本条只读，请从原应用继续")
	}
	if b.Identity != p.identity(l) || !l.valid() {
		return errors.New("会话已变，请重新选择")
	}
	w := p.work[l.key]
	if b.Action == "stop" && w != nil && w.State == "running" && w.Stoppable && w.Nonce == b.Nonce {
		w.Stoppable = false
		w.Note = "已请求中断，等待确认"
		w.Stop <- struct{}{}
		return nil
	}
	if b.Action == "cancel" && w != nil && w.State == "pending" && w.Nonce == b.Nonce {
		w.State = "canceled"
		w.Note = "已撤回待发消息"
		w.Text = ""
		return nil
	}
	if b.Action == "accept" || b.Action == "decline" {
		if w == nil || w.State != "approval" || b.Request == "" || b.Request != w.Request || w.Deadline != 0 && time.Now().UnixMilli() >= w.Deadline {
			return errors.New("审批已过期")
		}
		select {
		case w.Answer <- b.Action:
			w.State = "running"
			w.Note = "已提交一次性选择"
			w.Request = ""
			w.Review = ""
			return nil
		default:
			return errors.New("已处理，请等待")
		}
	}
	if b.Action != "send" || len(b.Text) > 12000 || strings.TrimSpace(b.Text) == "" {
		return errors.New("请输入 1 至 12000 字节的消息")
	}
	if len(p.receipts) >= 4096 {
		return errors.New("本次运行的接收记录已满，请重启网关")
	}
	if _, seen := p.receipts[b.Nonce]; !uuid.MatchString(b.Nonce) || seen {
		return errors.New("重复或无效的发送编号，请先核对会话")
	}
	if w != nil && (w.State == "delivering" || w.State == "running" || w.State == "approval" || w.State == "pending") {
		return errors.New("有任务在处理，请勿重复发送")
	}
	info, e := os.Stat(l.path)
	if e != nil || b.Rev != revision(info) {
		return errors.New("会话刚有更新，读完最新消息后再发送")
	}
	if t != p.identify(l) {
		return errors.New("会话来源已变化")
	}
	if b.Codex != nil {
		if _, _, _, err := b.Codex.policy(p, t); err != nil {
			return err
		}
	}
	job := &Work{Selected: b.Codex, Nonce: b.Nonce, Stop: make(chan struct{}, 1), Text: b.Text, Created: time.Now(), State: "pending", Note: "等待下一次模型调用 · 最长 10 分钟"}
	if t.Kind == "queue" {
		job.Deadline = job.Created.Add(10 * time.Minute).UnixMilli()
		p.record(l, b.Nonce)
		p.work[l.key] = job
		return nil
	}
	if p.status == "running" {
		return errors.New("请等本项目的独立提问完成")
	}
	if l.active() {
		return errors.New("未能确认最近一轮结束，请在电脑上继续")
	}
	codexBin, ok := resolveCodexBinary()
	if !ok {
		return errors.New("电脑找不到 Codex CLI")
	}
	for key, j := range p.work {
		if p.targets[key].Kind == "resume" && (j.State == "running" || j.State == "approval") {
			return errors.New("这个项目有其他轮次在处理")
		}
	}
	p.record(l, b.Nonce)
	job.State = "running"
	job.Note = "核对可见性、目录和线程…"
	p.work[l.key] = job
	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 12*time.Minute)
		defer cancel()
		cmd := exec.CommandContext(ctx, codexBin, "app-server", "--listen", "stdio://")
		cmd.Dir = p.Root
		err := runCodex(ctx, cmd, p, l, t, b, job)
		p.mu.Lock()
		defer p.mu.Unlock()
		job.Stoppable = false
		job.Request = ""
		job.Review = ""
		if errors.Is(err, stopped) {
			job.State = "stopped"
			job.Note = "本轮已中断"
			return
		}
		if err != nil {
			job.State = "error"
			job.Note = err.Error()
			return
		}
		job.State = "done"
		job.Note = "本轮已完成"
		job.Text = ""
	}()
	return nil
}

func runCodex(ctx context.Context, cmd *exec.Cmd, p *Project, l Log, t Target, b Send, w *Work) error {
	errConn := errors.New("连接中断，结果未确认。请检查原会话，不自动重试")
	out, e := cmd.StdoutPipe()
	if e != nil {
		return errConn
	}
	in, e := cmd.StdinPipe()
	if e != nil {
		return errConn
	}
	if cmd.Start() != nil {
		return errors.New("Codex 启动失败")
	}
	defer func() {
		in.Close()
		if cmd.Process != nil {
			cmd.Process.Kill()
		}
		cmd.Wait()
	}()
	return talk(ctx, out, in, p, l, t, b, w)
}

type Thread struct {
	ID, Cwd, Path, ModelProvider string
	Status                       struct{ Type string }
}

func (t Thread) check(p *Project, l Log, target Target) bool {
	return t.ID == target.ID && same(t.Cwd, p.Root) && same(t.Path, l.path) && (t.Status.Type == "idle" || t.Status.Type == "notLoaded")
}

// Local official app-server, one new turn per explicit send. No attachment to a running desktop turn.
var stopped = errors.New("已中断")

func talk(ctx context.Context, out io.Reader, in io.Writer, p *Project, l Log, t Target, b Send, w *Work) error {
	var control Controls
	if b.Codex != nil {
		control = *b.Codex
	}
	scope, approvalPolicy, reviewer, err := control.policy(p, t)
	if err != nil {
		return err
	}
	enc := json.NewEncoder(in)
	sc := bufio.NewScanner(out)
	sc.Buffer(nil, 12<<20)
	send := func(id int, method string, params object) error {
		return enc.Encode(object{"id": id, "method": method, "params": params})
	}
	if send(1, "initialize", hello()) != nil {
		return errors.New("无法初始化 Codex")
	}
	step := 1
	provider := ""
	resume := func() error {
		fi, e := os.Stat(l.path)
		if e != nil || revision(fi) != b.Rev || !l.valid() || l.active() {
			return errors.New("会话刚有更新，请重新读取")
		}
		step = 4
		return send(4, "thread/resume", object{"threadId": t.ID, "cwd": p.Root, "sandbox": scope, "approvalPolicy": approvalPolicy, "approvalsReviewer": reviewer, "excludeTurns": true})
	}
	turn := ""
	seq := 0
	invalid := errors.New("线程不可见、记录已变化、权限不符或仍在运行，请在电脑确认")
	interrupt := errors.New("连接中断，结果未确认。先检查原会话")
	note := func(s string) { p.mu.Lock(); w.Note = s; p.mu.Unlock() }
	// One writer, separate event reader: resolving or cancelling an approval must not block the event stream.
	incoming := make(chan []byte)
	done := make(chan struct{})
	defer close(done)
	go func() {
		defer close(incoming)
		for sc.Scan() {
			line := bytes.Clone(sc.Bytes())
			select {
			case incoming <- line:
			case <-done:
				return
			}
		}
	}()
	var approval json.RawMessage
	var choices chan string
	var timer <-chan time.Time
	clearApproval := func(msg string) {
		approval = nil
		choices = nil
		timer = nil
		p.mu.Lock()
		defer p.mu.Unlock()
		w.State = "running"
		w.Answer = nil
		w.Review = ""
		w.Request = ""
		w.Note = msg
	}
	interrupting := false
	for {
		var line []byte
		var decision string
		select {
		case <-ctx.Done():
			return interrupt
		case <-w.Stop:
			if turn != "" && !interrupting {
				if send(90, "turn/interrupt", object{"threadId": t.ID, "turnId": turn}) != nil {
					return interrupt
				}
				interrupting = true
			}
			continue
		case <-timer:
			decision = "decline"
		case decision = <-choices:
		case msg, ok := <-incoming:
			if !ok {
				return interrupt
			}
			line = msg
		}
		if decision != "" {
			if enc.Encode(object{"id": approval, "result": object{"decision": decision}}) != nil {
				return interrupt
			}
			if decision == "accept" {
				clearApproval("已发送本次允许决定")
			} else {
				clearApproval("已拒绝或审批超时")
			}
			continue
		}
		var m struct {
			ID     json.RawMessage
			Method string
			Result json.RawMessage
			Params struct {
				ThreadID, TurnID, Reason, Command, Cwd, GrantRoot, Kind, ItemID, Delta string
				NetworkApprovalContext                                                 *object
				RequestID                                                              json.RawMessage
				Plan                                                                   []struct{ Step, Status string }
				Turn                                                                   struct{ ID, Status string }
				Item                                                                   struct{ Type string }
			}
			Error *struct{ Code int }
		}
		if json.Unmarshal(line, &m) != nil {
			continue
		}
		if m.Method != "" {
			a := m.Params
			if len(m.ID) != 0 {
				// Do not grant persistent policy changes or permission to leave the configured workspace.
				if m.Method != "item/commandExecution/requestApproval" && m.Method != "item/fileChange/requestApproval" {
					enc.Encode(object{"id": m.ID, "error": object{"code": -32601, "message": "Open the desktop app for this request"}})
					continue
				}
				if turn != "" && !interrupting && approval == nil && a.ThreadID == t.ID && a.TurnID == turn &&
					scope == "workspace-write" && reviewer == "user" && a.GrantRoot == "" && a.Command != "" && len(a.Command) <= 3600 &&
					same(a.Cwd, p.Root) && a.NetworkApprovalContext == nil && (a.Kind == "" || a.Kind == "command") &&
					m.Method == "item/commandExecution/requestApproval" {
					seq++
					approval = m.ID
					choices = make(chan string, 1)
					timer = time.After(2 * time.Minute)
					p.mu.Lock()
					w.State = "approval"
					w.Deadline = time.Now().Add(2 * time.Minute).UnixMilli()
					w.Answer = choices
					w.Request = fmt.Sprintf("%d-%d", w.Created.UnixNano(), seq)
					w.Review = "工作目录：" + a.Cwd + "\n申请原因：" + clip(a.Reason, 800) + "\n\n" + a.Command
					w.Note = "等待一次性命令审批 · 2 分钟内有效"
					p.mu.Unlock()
				} else if enc.Encode(object{"id": m.ID, "result": object{"decision": "decline"}}) != nil {
					return interrupt
				}
				continue
			}
			if m.Method == "serverRequest/resolved" && a.ThreadID == t.ID && approval != nil && bytes.Equal(a.RequestID, approval) {
				clearApproval("审批请求已结束")
				continue
			}
			if a.ThreadID != t.ID || turn == "" {
				continue
			}
			if m.Method == "turn/completed" && a.Turn.ID == turn {
				if a.Turn.Status == "interrupted" {
					return stopped
				}
				if a.Turn.Status == "completed" {
					return nil
				}
				return errors.New("本轮未完成，请检查原应用")
			}
			if m.Method == "turn/plan/updated" && a.TurnID == turn {
				var plan []string
				for _, step := range a.Plan {
					icon := "○"
					if step.Status == "completed" {
						icon = "✓"
					} else if step.Status == "inProgress" {
						icon = "→"
					}
					plan = append(plan, icon+"  "+clip(step.Step, 512))
					if len(plan) >= 40 {
						break
					}
				}
				p.mu.Lock()
				w.Plan = strings.Join(plan, "\n\n")
				p.mu.Unlock()
			}
			if m.Method == "item/agentMessage/delta" && a.TurnID == turn && a.Delta != "" {
				if w.OnDelta != nil {
					itemID := a.ItemID
					if itemID == "" {
						itemID = "turn_" + turn
					}
					w.OnDelta(itemID, a.Delta)
				}
				continue
			}
			if m.Method == "item/started" && a.TurnID == turn && approval == nil && !interrupting {
				switch a.Item.Type {
				case "commandExecution":
					note("正在运行项目命令")
				case "fileChange":
					note("正在处理文件")
				case "agentMessage":
					note("正在生成回答")
				}
			}
			continue
		}
		if string(m.ID) == "90" && m.Error != nil {
			note("未能中断，请在电脑上核实")
			continue
		}
		if step >= 30 && step <= 33 && string(m.ID) == fmt.Sprint(step) {
			var page ModelPage
			if m.Error != nil || json.Unmarshal(m.Result, &page) != nil {
				return noCatalog
			}
			if control.matches(page.picks()) {
				if resume() != nil {
					return invalid
				}
			} else if page.NextCursor != "" && step < 33 {
				step++
				if send(step, "model/list", modelParams(provider, page.NextCursor)) != nil {
					return interrupt
				}
			} else {
				return badChoice
			}
			continue
		}
		if step > 5 || !bytes.Equal(m.ID, []byte(fmt.Sprint(step))) {
			continue
		}
		if m.Error != nil {
			return errors.New("Codex 未接受这一步，请检查版本、登录状态和原会话")
		}
		var res struct {
			Model, ModelProvider string
			Data                 []Thread
			Thread               Thread
			Turn                 struct{ ID string }
			Cwd                  string
			Sandbox              struct {
				Type          string
				NetworkAccess *bool
				WritableRoots []string
			}
			ApprovalsReviewer string
			ApprovalPolicy    string
		}
		if json.Unmarshal(m.Result, &res) != nil {
			return invalid
		}
		switch step {
		case 1:
			if enc.Encode(object{"method": "initialized"}) != nil {
				return interrupt
			}
			if send(2, "thread/list", listThread(p, t)) != nil {
				return interrupt
			}
		case 2:
			if len(res.Data) != 1 || !res.Data[0].check(p, l, t) {
				return invalid
			}
			provider = res.Data[0].ModelProvider
			if send(3, "thread/read", object{"threadId": t.ID, "includeTurns": false}) != nil {
				return interrupt
			}
		case 3:
			if !res.Thread.check(p, l, t) {
				return invalid
			}
			fi, e := os.Stat(l.path)
			if e != nil || revision(fi) != b.Rev || l.active() {
				return invalid
			}
			if res.Thread.ModelProvider != provider {
				return invalid
			}
			if control.Model != "" {
				step = 30
				if send(step, "model/list", modelParams(provider, "")) != nil {
					return interrupt
				}
			} else if resume() != nil {
				return invalid
			}
			continue
		case 4:
			policy := "readOnly"
			if scope == "workspace-write" {
				policy = "workspaceWrite"
			}
			for _, root := range res.Sandbox.WritableRoots {
				if !same(root, p.Root) {
					return invalid
				}
			}
			if !same(res.Cwd, p.Root) || res.Sandbox.NetworkAccess == nil || *res.Sandbox.NetworkAccess || !res.Thread.check(p, l, t) || res.Sandbox.Type != policy || res.ApprovalPolicy != approvalPolicy || res.ApprovalsReviewer != reviewer || (control.Model != "" && res.ModelProvider != provider) {
				return invalid
			}
			fi, e := os.Stat(l.path)
			if e != nil || revision(fi) != b.Rev || l.active() {
				return invalid
			}
			note("已连接原线程，等待回答")
			params := object{"threadId": t.ID, "input": []object{{"type": "text", "text": b.Text, "text_elements": []string{}}}}
			selected := res.Model
			if control.Model != "" {
				params["model"] = control.Model
				selected = control.Model
			}
			if control.Effort != "" {
				params["effort"] = control.Effort
			}
			if control.Speed != "" {
				params["serviceTierForTurn"] = control.Speed
			}
			p.mu.Lock()
			w.ActiveModel = brief(selected, 64)
			p.mu.Unlock()
			if send(5, "turn/start", params) != nil {
				return interrupt
			}
		case 5:
			p.mu.Lock()
			w.Started = res.Turn.ID != ""
			w.Stoppable = w.Started
			p.mu.Unlock()
			turn = res.Turn.ID
			if turn == "" {
				return interrupt
			}
		}
		step++
	}
}
