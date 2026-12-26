package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"os/exec"
	"slices"
	"time"
)

// Picker data comes from the same configured CLI provider as the conversation.
// Only send picker fields; never return thread/list rows or provider config.
type ModelPage struct {
	Data []struct {
		Model, DisplayName, DefaultReasoningEffort string
		Hidden                                     bool
		SupportedReasoningEfforts                  []struct{ ReasoningEffort string }
		ServiceTiers                               []struct{ ID, Name string }
	}
	NextCursor string
}
type Speed struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}
type Pick struct {
	Model   string   `json:"model"`
	Name    string   `json:"name"`
	Efforts []string `json:"efforts"`
	Default string   `json:"default"`
	Speeds  []Speed  `json:"speeds"`
}
type Controls struct {
	Model    string `json:"model,omitempty"`
	Effort   string `json:"effort,omitempty"`
	Speed    string `json:"speed,omitempty"`
	Approval string `json:"approval,omitempty"`
}

var badChoice = errors.New("电脑当前不支持所选模型、推理或速度，请重新选择")
var badGrant = errors.New("该审批模式未在电脑开放")
var noCatalog = errors.New("未读到当前 Codex 模型目录，请检查 CLI、账号与会话")

func (c Controls) policy(p *Project, t Target) (scope, approval, reviewer string, err error) {
	scope, approval, reviewer = t.Scope, "on-request", "user"
	switch c.Approval {
	case "", "ask":
	case "read":
		scope = "read-only"
	case "strict":
		if t.Scope != "workspace-write" {
			err = badGrant
		}
		approval = "untrusted"
	case "auto":
		if t.Scope != "workspace-write" || !p.CodexAutoReview {
			err = badGrant
		}
		reviewer = "auto_review"
	default:
		err = badGrant
	}
	if t.Kind != "resume" || (scope != "workspace-write" && scope != "read-only") {
		err = badGrant
	}
	if c.Model == "" && (c.Speed != "" || c.Effort != "") || len(c.Model) > 180 || len(c.Speed) > 64 || len(c.Effort) > 64 {
		err = badChoice
	}
	return
}
func (c Controls) matches(models []Pick) bool {
	for _, m := range models {
		if c.Model != m.Model || c.Effort != "" && !slices.Contains(m.Efforts, c.Effort) {
			continue
		}
		return c.Speed == "" || c.Speed == "default" || slices.ContainsFunc(m.Speeds, func(s Speed) bool { return s.ID == c.Speed })
	}
	return false
}
func (page ModelPage) picks() []Pick {
	var out []Pick
	for _, m := range page.Data {
		if m.Hidden || m.Model == "" || len(m.Model) > 180 {
			continue
		}
		x := Pick{Model: m.Model, Name: brief(m.DisplayName, 64), Efforts: []string{}, Speeds: []Speed{}}
		if x.Name == "" {
			x.Name = m.Model
		}
		for _, e := range m.SupportedReasoningEfforts {
			if e.ReasoningEffort != "" && len(e.ReasoningEffort) <= 64 {
				x.Efforts = append(x.Efforts, e.ReasoningEffort)
			}
		}
		if slices.Contains(x.Efforts, m.DefaultReasoningEffort) {
			x.Default = m.DefaultReasoningEffort
		}
		for _, s := range m.ServiceTiers {
			if s.ID != "" && s.ID != "default" && len(s.ID) <= 64 {
				x.Speeds = append(x.Speeds, Speed{s.ID, brief(s.Name, 40)})
			}
		}
		out = append(out, x)
	}
	return out
}
func listThread(p *Project, t Target) object {
	return object{"currentAccountOnly": true, "includedThreadIds": []string{t.ID}, "cwd": p.Root, "limit": 1, "sourceKinds": []string{"cli", "vscode", "exec", "appServer"}}
}
func modelParams(provider, cursor string) object {
	q := object{"includeHidden": false, "limit": 100}
	if provider != "" {
		q["modelProvider"] = provider
	}
	if cursor != "" {
		q["cursor"] = cursor
	}
	return q
}
func hello() object {
	return object{"clientInfo": object{"name": "alice_is_watching", "title": "AliceIsWatching", "version": "1.2"}}
}

var discovering = make(chan struct{}, 1)

func catalog(ctx context.Context, p *Project, l Log) ([]Pick, error) {
	t := p.targets[l.key]
	if t.Kind != "resume" || t != p.identify(l) {
		return nil, badGrant
	}
	select {
	case discovering <- struct{}{}:
		defer func() { <-discovering }()
	default:
		return nil, errors.New("目录正在读取，稍后再试")
	}
	codexBin, ok := resolveCodexBinary()
	if !ok {
		return nil, noCatalog
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, codexBin, "app-server", "--listen", "stdio://")
	cmd.Dir = p.Root
	out, e := cmd.StdoutPipe()
	if e != nil {
		return nil, noCatalog
	}
	in, e := cmd.StdinPipe()
	if e != nil {
		return nil, noCatalog
	}
	if cmd.Start() != nil {
		return nil, noCatalog
	}
	defer func() { in.Close(); cancel(); cmd.Wait() }()
	scan := bufio.NewScanner(out)
	scan.Buffer(nil, 4<<20)
	enc := json.NewEncoder(in)
	query := func(id int, method string, args object, dst any) bool {
		if enc.Encode(object{"id": id, "method": method, "params": args}) != nil {
			return false
		}
		for scan.Scan() {
			var m struct {
				ID     int
				Method string
				Result json.RawMessage
			}
			if json.Unmarshal(scan.Bytes(), &m) == nil && m.Method == "" && m.ID == id {
				return len(m.Result) > 0 && json.Unmarshal(m.Result, dst) == nil
			}
		}
		return false
	}
	var meta struct{ Data []Thread }
	if !query(1, "initialize", hello(), &struct{}{}) || enc.Encode(object{"method": "initialized"}) != nil ||
		!query(2, "thread/list", listThread(p, t), &meta) || len(meta.Data) != 1 || !meta.Data[0].check(p, l, t) {
		return nil, noCatalog
	}
	var picks []Pick
	cursor := ""
	for n := 0; n < 4; n++ {
		var page ModelPage
		if !query(3+n, "model/list", modelParams(meta.Data[0].ModelProvider, cursor), &page) {
			return nil, noCatalog
		}
		picks = append(picks, page.picks()...)
		if page.NextCursor == "" {
			break
		}
		cursor = page.NextCursor
	}
	if len(picks) == 0 || !l.valid() {
		return nil, noCatalog
	}
	return picks, nil
}
