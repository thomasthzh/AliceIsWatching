package main

import (
	"context"
	"errors"
	"regexp"
	"strings"
)

// Search the same allowlisted, visible messages as the reader. There is no
// disk index of conversations, tool arguments or hidden provider content.
type SearchRequest struct {
	Query, Agent, Identity string
	Slot                   int
	Before                 int64
}

func snippet(s string, start, end int) string {
	left, right := []rune(s[:start]), []rune(s[end:])
	pre, post := "", ""
	if len(left) > 30 {
		left = left[len(left)-30:]
		pre = "…"
	}
	if len(right) > 60 {
		right = right[:60]
		post = "…"
	}
	return pre + string(left) + s[start:end] + string(right) + post
}

func (h *Host) search(ctx context.Context, req SearchRequest) (object, error) {
	q := strings.TrimSpace(req.Query)
	if len(q) == 0 || len(q) > 384 || req.Slot < 0 || req.Before < 0 {
		return nil, errors.New("请输入 1 至 384 字节的关键词")
	}
	needle := regexp.MustCompile("(?i)" + regexp.QuoteMeta(q))
	type target struct {
		p *Project
		l Log
	}
	var all []target
	for _, p := range h.allProjects() {
		for _, l := range p.logs {
			if req.Agent == "" || req.Agent == l.agent {
				all = append(all, target{p, l})
			}
		}
	}
	results := []object{}
	i, before := req.Slot, req.Before
	if req.Identity != "" && h.lib != nil && (i >= len(all) || req.Identity != all[i].p.identity(all[i].l)) {
		i = len(all) + 1
		for k, x := range all {
			if x.p.identity(x.l) == req.Identity {
				i = k
				break
			}
		}
	}
	if i > len(all) || (before != 0 && (i == len(all) || req.Identity != all[i].p.identity(all[i].l))) {
		return nil, errors.New("会话顺序已变，请重新搜索")
	}
	skipped := 0
	// Bounded CPU and IO per request. Subsequent pages continue on byte boundaries.
	for pages := 0; i < len(all) && pages < 12 && len(results) < 16; pages++ {
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		t := all[i]
		id := t.p.identity(t.l)
		pos := before
		if pos == 0 {
			pos = -1
		}
		pg, err := t.l.readPage(pos, 512, true)
		if err != nil {
			i++
			skipped++
			before = 0
			continue
		}
		resume := false
		for j := len(pg.List) - 1; j >= 0; j-- {
			m := pg.List[j]
			at := needle.FindStringIndex(m.Text)
			if at == nil {
				continue
			}
			results = append(results, object{"identity": id, "key": t.l.key, "mark": m.Mark, "offset": m.ID,
				"role": m.Role, "time": m.Time, "deep": at[1] > 12000, "excerpt": snippet(m.Text, at[0], at[1])})
			if len(results) == 16 && m.ID > 0 {
				before = m.ID
				resume = true
				break
			}
		}
		if resume {
			break
		}
		if !pg.More || pg.Before <= 0 || before > 0 && pg.Before >= before {
			i++
			before = 0
		} else {
			before = pg.Before
		}
	}
	res := object{"hits": results, "skipped": skipped, "more": i < len(all), "slot": i, "before": before}
	if i < len(all) {
		res["identity"] = all[i].p.identity(all[i].l)
	}
	return res, nil
}
