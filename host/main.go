package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	_ "embed"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

//go:embed setup.ps1
var wizard string

type Host struct {
	lib      *library
	slots    []string
	mark     *Bookmark
	projects []*Project
	mx       sync.Mutex
	pin      string
	token    string
	expires  time.Time
	attempts int
	busy     sync.Mutex
	cache    map[string]map[string]any

	// Protocol v2.0 subsystems (single gateway & identity writer).
	dataDir       string
	identity      *HostIdentity
	devices       *DeviceRegistry
	pairing       *PairingManager
	hub           *EventHub
	receipts      *ReceiptStore
	approvals     *ApprovalStore
	artifacts     *ArtifactRegistry
	dshBridge     *DSHBridge
	agQueue       *AGHookQueue
	localAdmin    *LocalAdminAuth
	pairLimit     *pairRateLimiter
	adminSock     net.Listener
	skipTailscale bool
	serveOverride *ServeStatus
	tailState     sync.Mutex
	tailPos       map[string]int64
}

func (h *Host) rotate() string {
	h.mx.Lock()
	defer h.mx.Unlock()
	n, e := rand.Int(rand.Reader, big.NewInt(1000000000000))
	if e != nil {
		panic(e)
	}
	h.pin = fmt.Sprintf("%012d", n)
	h.token = ""
	h.expires = time.Now().Add(10 * time.Minute)
	h.attempts = 0
	return h.pin
}
func (h *Host) pair(code string) string {
	h.mx.Lock()
	defer h.mx.Unlock()
	if h.pin == "" || time.Now().After(h.expires) || h.attempts >= 8 {
		return ""
	}
	h.attempts++
	if subtle.ConstantTimeCompare([]byte(h.pin), []byte(code)) != 1 {
		return ""
	}
	b := make([]byte, 32)
	if _, e := rand.Read(b); e != nil {
		return ""
	}
	h.token = base64.RawURLEncoding.EncodeToString(b)
	h.pin = ""
	return h.token
}
func (h *Host) home() []byte { return h.dashboard("", 0) }
func (h *Host) dashboard(epoch string, after uint64) []byte {
	h.busy.Lock()
	defer h.busy.Unlock()
	if h.cache == nil {
		h.cache = make(map[string]map[string]any)
	}
	items := []any{}
	var link *Bookmark
	for _, p := range h.projects {
		threads := []any{}
		for _, l := range p.logs {
			fi, valid := l.current()
			obj := h.cache[l.key]
			if valid && (obj == nil || obj["rev"] != revision(fi)) {
				obj = l.card()
				h.cache[l.key] = obj
			}
			if !valid {
				threads = append(threads, object{"key": l.key, "identity": "invalid-" + l.key, "agent": l.agent, "title": "来源已变化", "hint": "请在电脑重新选择记录", "invalid": true, "rev": "invalid"})
			} else {
				threads = append(threads, p.decorate(l, obj))
				if h.mark != nil && h.mark.Key == l.key && time.Now().UnixMilli()-h.mark.Created < 900000 {
					link = h.mark
				}
			}
		}
		p.mu.Lock()
		items = append(items, map[string]any{"key": p.key, "name": p.Name, "threads": threads, "preview": p.Preview, "review": p.Review, "status": p.status, "question": p.question, "result": p.result, "seq": p.seq})
		p.mu.Unlock()
	}
	body := object{"projects": items, "handoff": link, "continuity": true, "search": true}
	if h.lib != nil {
		s := h.lib.current.Load()
		body["library"] = s.delta(epoch, after)
		if h.mark != nil && time.Now().UnixMilli()-h.mark.Created < 900000 {
			if item := s.byKey[h.mark.Key]; item != nil && item.project != nil && item.project.identity(item.project.logs[0]) == h.mark.Identity {
				body["handoff"] = h.mark
			}
		}
	}
	b, _ := json.Marshal(body)
	return b
}
func (h *Host) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if strings.HasPrefix(r.URL.Path, "/v2/") {
		h.serveV2(w, r)
		return
	}
	rc := http.NewResponseController(w)
	_ = rc.SetWriteDeadline(time.Now().Add(32 * time.Second))
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	fail := func(code int, s string) {
		w.WriteHeader(code)
		json.NewEncoder(w).Encode(map[string]string{"error": s})
	}
	send := func(obj any) { json.NewEncoder(w).Encode(obj) }
	if r.Header.Get("Origin") != "" {
		fail(403, "仅接收原生客户端请求")
		return
	}
	if r.URL.Path == "/v1/pair" {
		w.WriteHeader(http.StatusGone)
		json.NewEncoder(w).Encode(map[string]string{
			"code":    "v1_pair_disabled",
			"message": "v1 pairing is disabled; use Protocol v2 signed QR pairing (/v2/pair)",
			"error":   "v1 配对已关闭，请使用 v2 签名二维码配对",
		})
		return
	}
	h.mx.Lock()
	ok := h.token != "" && subtle.ConstantTimeCompare([]byte("Bearer "+h.token), []byte(r.Header.Get("Authorization"))) == 1
	h.mx.Unlock()
	if !ok {
		fail(401, "配对已过期，请回到「连接」重新配对。")
		return
	}
	// P0-01: Legacy v1 tokens are strictly read-only fallback; reject any mutating endpoint with 403 v1_readonly.
	if r.Method == "POST" && (r.URL.Path == "/v1/ask" || r.URL.Path == "/v1/follow") {
		w.WriteHeader(http.StatusForbidden)
		json.NewEncoder(w).Encode(map[string]string{
			"code":    "v1_readonly",
			"message": "legacy v1 authorization is strictly read-only; pair with Protocol v2 for write actions",
			"error":   "旧版 v1 授权仅限只读回退，写操作请升级 v2 配对",
		})
		return
	}
	if r.Method != "GET" && !(r.Method == "POST" && r.URL.Path == "/v1/search") {
		fail(405, "不支持此请求")
		return
	}
	if r.URL.Path == "/v1/search" && r.Method == "POST" {
		var query SearchRequest
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&query) != nil {
			fail(400, "请检查搜索条件")
			return
		}
		res, err := h.search(r.Context(), query)
		if err != nil {
			fail(400, err.Error())
			return
		}
		send(res)
		return
	}
	q := r.URL.Query()
	if r.URL.Path == "/v1/home" {
		after, _ := strconv.ParseUint(q.Get("cursor"), 10, 64)
		b := h.dashboard(q.Get("library"), after)
		etag := fmt.Sprintf("\"%x\"", sha256.Sum256(b))
		w.Header().Set("ETag", etag)
		if etag == r.Header.Get("If-None-Match") {
			w.WriteHeader(304)
			return
		}
		w.Write(b)
		return
	}
	projects := h.projects
	if h.lib != nil && strings.HasPrefix(q.Get("key"), "a-") {
		switch r.URL.Path {
		case "/v1/page", "/v1/message", "/v1/artifact", "/v1/harness":
		default:
			fail(403, "自动发现的会话只开放历史阅读")
			return
		}
		entry := h.lib.current.Load().byKey[q.Get("key")]
		if entry == nil || entry.project == nil {
			fail(404, "记录已变化，正在同步")
			return
		}
		p := entry.project
		if r.Method != "GET" || q.Get("identity") != p.identity(p.logs[0]) {
			fail(409, "会话已变化，请刷新")
			return
		}
		projects = []*Project{p}
	}
	for _, p := range projects {
		if r.Method == "GET" && (r.URL.Path == "/v1/models" || r.URL.Path == "/v1/harness") {
			for _, l := range p.logs {
				if l.key != q.Get("key") {
					continue
				}
				if p.identity(l) != q.Get("identity") || !l.valid() {
					fail(409, "记录已变，请重新选择")
					return
				}
				if r.URL.Path == "/v1/models" {
					items, e := catalog(r.Context(), p, l)
					if e != nil {
						fail(409, e.Error())
						return
					}
					send(object{"models": items})
					return
				}
				report, e := l.harness()
				if e != nil {
					fail(409, "DSH 记录不可读，请刷新")
					return
				}
				send(report)
				return
			}
		}
		if r.URL.Path == "/v1/message" || r.URL.Path == "/v1/page" || r.URL.Path == "/v1/artifact" || r.URL.Path == "/v1/receipt" {
			for _, l := range p.logs {
				if l.key != q.Get("key") {
					continue
				}
				if (q.Get("identity") != "" || q.Has("at") || r.URL.Path == "/v1/receipt") && p.identity(l) != q.Get("identity") {
					fail(409, "会话标识已变，请重新选择")
					return
				}
				if r.URL.Path == "/v1/receipt" {
					send(p.receipt(l, q.Get("nonce")))
					return
				}
				if !l.valid() {
					if h.lib != nil && strings.HasPrefix(l.key, "a-") {
						h.lib.retry(l.key)
						fail(409, "会话已变化，正在重新发现")
					} else {
						fail(409, "记录已替换，请在电脑上重新选择")
					}
					return
				}
			}
		}
		if r.URL.Path == "/v1/follow" && r.Method == "POST" {
			for _, l := range p.logs {
				if l.key == q.Get("key") {
					var b Send
					if json.NewDecoder(http.MaxBytesReader(w, r.Body, 32000)).Decode(&b) != nil {
						fail(400, "消息格式不正确")
						return
					}
					if err := p.follow(l, b); err != nil {
						fail(409, err.Error())
						return
					}
					send(object{"accepted": true, "nonce": b.Nonce, "identity": b.Identity})
					return
				}
			}
		}
		if r.URL.Path == "/v1/artifact" && r.Method == "GET" && p.Artifacts {
			for _, l := range p.logs {
				if l.key == q.Get("key") {
					s, e := artifact(l, q.Get("name"))
					if e != nil {
						fail(404, "产物未开放或已变更")
						return
					}
					send(object{"text": s})
					return
				}
			}
		}
		if r.URL.Path == "/v1/message" {
			for _, l := range p.logs {
				if l.key == q.Get("key") {
					off, err := strconv.ParseInt(q.Get("id"), 10, 64)
					if err != nil {
						fail(400, "请选择消息")
						return
					}
					m, e := l.message(off)
					if e != nil {
						fail(404, "消息已变化，请刷新")
						return
					}
					if q.Has("mark") && q.Get("mark") != m.Mark {
						fail(409, "原文已变化，请刷新")
						return
					}
					send(m)
					return
				}
			}
		}
		if r.URL.Path == "/v1/page" {
			for _, l := range p.logs {
				if l.key == q.Get("key") {
					before, e := strconv.ParseInt(q.Get("before"), 10, 64)
					if e != nil {
						before = -1
					}
					if q.Has("at") {
						off, err := strconv.ParseInt(q.Get("at"), 10, 64)
						if err != nil {
							fail(400, "位置不正确")
							return
						}
						window, err := l.forward(off, q.Get("mark"))
						if err != nil {
							send(object{"miss": true})
							return
						}
						send(window)
						return
					}
					page, e := l.page(before, pageSize)
					if e != nil {
						fail(404, "电脑上的会话记录暂时不可读")
						return
					}
					// Only send the appended records if the client still has an anchor
					// in the latest window. A longer gap falls back to a fresh page.
					if after, err := strconv.ParseInt(q.Get("after"), 10, 64); err == nil && before < 0 {
						for i, m := range page.List {
							if m.ID == after && (!q.Has("mark") || q.Get("mark") == m.Mark) {
								page.List = page.List[i+1:]
								page.Delta = true
								break
							}
						}
					}
					send(page)
					return
				}
			}
		}
		if p.key != q.Get("key") {
			continue
		}
		switch r.URL.Path {
		case "/v1/changes":
			snapshot, err := p.changes()
			if err != nil {
				fail(400, err.Error())
				return
			}
			send(snapshot)
			return
		case "/v1/files":
			a, e := p.files()
			if e != nil {
				fail(400, e.Error())
				return
			}
			total := len(a)
			term := strings.ToLower(q.Get("q"))
			if term != "" {
				b := []Entry{}
				for _, x := range a {
					if strings.Contains(strings.ToLower(x.Name), term) {
						b = append(b, x)
					}
				}
				a = b
			}
			send(map[string]any{"total": total, "count": len(a), "list": a[:min(len(a), 240)]})
			return
		case "/v1/file":
			body, e := p.readFile(q.Get("name"), q.Get("diff") == "1")
			if e != nil {
				fail(400, e.Error())
				return
			}
			send(map[string]string{"text": body})
			return
		case "/v1/ask":
			if r.Method != "POST" {
				fail(405, "提问请用 POST")
				return
			}
			var b struct{ Text string }
			if json.NewDecoder(http.MaxBytesReader(w, r.Body, 24000)).Decode(&b) != nil {
				fail(400, "问题格式不正确")
				return
			}
			if e := p.ask(b.Text); e != nil {
				fail(400, e.Error())
				return
			}
			send(map[string]bool{"accepted": true})
			return
		}
	}
	fail(404, "会话已变化或此项目只开放历史阅读")
}
func readProjects(path string) ([]*Project, error) {
	b, err := os.ReadFile(path)
	if os.IsNotExist(err) && len(os.Args) == 2 && os.Args[1] == "--configure" {
		c := exec.Command("powershell.exe", "-NoProfile", "-STA", "-Command", wizard)
		c.Stderr = os.Stderr
		b, err = c.Output()
		if err != nil || len(bytes.TrimSpace(b)) == 0 {
			return nil, errors.New("已取消配置，未开启服务")
		}
		b = bytes.TrimPrefix(b, []byte("\xef\xbb\xbf"))
		if !json.Valid(b) {
			return nil, errors.New("配置未完成，未开启服务")
		}
		fp, e := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
		if e != nil {
			return nil, e
		}
		_, e = fp.Write(b)
		fp.Close()
		if e != nil {
			return nil, e
		}
	} else if err != nil {
		return nil, err
	}
	var ps []*Project
	if json.Unmarshal(bytes.TrimPrefix(b, []byte("\xef\xbb\xbf")), &ps) != nil || len(ps) == 0 {
		return nil, errors.New("请检查 projects.json 项目数组")
	}
	bindings := map[string]bool{}
	for i, p := range ps {
		if p == nil {
			return nil, errors.New("项目为空")
		}
		if e := p.init(i); e != nil {
			return nil, e
		}
		for _, l := range p.logs {
			t := p.targets[l.key]
			if t.Kind == "open" {
				continue
			}
			binding := l.agent + ":" + strings.ToLower(t.ID)
			if bindings[binding] {
				return nil, errors.New("同一 Agent 会话只能启用一次交互，请核对项目列表")
			}
			bindings[binding] = true
		}
	}
	return ps, nil
}
func validateLoopbackListenAddr(addr string) (string, error) {
	if strings.TrimSpace(addr) == "" {
		return "127.0.0.1:47821", nil
	}
	host, port, err := net.SplitHostPort(strings.TrimSpace(addr))
	if err != nil {
		return "", errors.New("listen address must be 127.0.0.1:<port>")
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return "", errors.New("refusing non-loopback bind address (must bind 127.0.0.1)")
	}
	p, err := strconv.Atoi(port)
	if err != nil || p < 0 || p > 65535 {
		return "", errors.New("invalid listen port")
	}
	return net.JoinHostPort("127.0.0.1", port), nil
}

func run() error {
	ex, _ := os.Executable()
	path := filepath.Join(filepath.Dir(ex), "projects.json")
	loc := localRoots()
	auto := true
	explicit := false
	if len(os.Args) > 2 {
		return errors.New("用法：AliceIsWatchingHost.exe [--inventory | --configure | 配置路径]")
	}
	if len(os.Args) == 2 {
		switch os.Args[1] {
		case "--inventory":
			discover(loc, nil).print()
			return nil
		case "--configure":
			explicit = true
		default:
			path = os.Args[1]
			auto = false
			explicit = true
		}
	}
	listenAddr, err := validateLoopbackListenAddr(os.Getenv("ALICE_WATCHING_LISTEN"))
	if err != nil {
		return err
	}
	dataDir, err := watchingDataDir()
	if err != nil {
		return err
	}
	gwLock, err := AcquireGatewayLock(dataDir, listenAddr)
	if err != nil {
		return errors.New("已有另一个 AliceIsWatching Host 实例在运行（gateway.lock 已锁定）")
	}
	defer gwLock.Release()

	var ps []*Project
	if _, e := os.Stat(path); explicit || !os.IsNotExist(e) {
		var err error
		ps, err = readProjects(path)
		if err != nil {
			if explicit {
				return err
			}
			fmt.Println("可选配置不可用，只自动读取会话历史：", err)
			ps = nil
		}
	}
	h := &Host{projects: ps}
	if err := h.InitV2(dataDir); err != nil {
		return fmt.Errorf("v2 身份与设备库初始化失败（Fail-Closed）: %w", err)
	}
	defer h.CloseV2()
	_ = h.StartAdminSocket()

	if auto {
		h.lib = newLibrary()
	}
	for _, p := range ps {
		if p.AntigravityHook {
			hook, e := h.hookServer()
			if e != nil {
				fmt.Println("本机 Antigravity 扩展未启动，回退原应用入口。")
				for _, pr := range ps {
					pr.AntigravityHook = false
					for _, l := range pr.logs {
						pr.targets[l.key] = pr.identify(l)
					}
				}
			} else {
				defer hook.Close()
			}
			break
		}
	}
	ln, e := net.Listen("tcp4", listenAddr)
	if e != nil {
		return fmt.Errorf("%s 端口被占用。请确认爱丽丝在看着你是否已在运行", listenAddr)
	}
	defer ln.Close()
	fmt.Printf("\n爱丽丝在看着你  /  AliceIsWatching 2.0      本机唯一网关 (%s)\n", ln.Addr().String())
	fmt.Printf("  机器指纹: %s  ·  别名: %s  ·  OS: %s\n", h.identity.ShortID(), h.identity.Alias, currentOSType())
	for _, p := range ps {
		fmt.Printf("  %s   %d 条会话   Codex 只读提问: %t\n", p.Name, len(p.logs), p.Review)
	}
	serveSt := InspectTailscale(context.Background())
	if serveSt.ServeActive && serveSt.HTTPSUrl != "" {
		fmt.Printf("  Tailscale Serve 已就绪: %s\n", serveSt.HTTPSUrl)
	} else {
		fmt.Println("  本机地址 http://" + ln.Addr().String() + "   ·   未自动改动网络（Inspect-Only）")
		fmt.Println("  首次使用时请显式执行：tailscale serve --bg --https=8443 http://127.0.0.1:47821")
	}
	if serveSt.FunnelActive {
		fmt.Println("  [安全警告] 检测到 Tailscale Funnel 已开启，请立即关闭 Funnel，仅限私网 Serve！")
	}
	printPairQR := func() {
		baseURL := serveSt.HTTPSUrl
		if baseURL == "" {
			baseURL = "https://localhost:8443"
		}
		bundle, err := h.pairing.CreatePairing(baseURL, 60*time.Second)
		if err != nil {
			fmt.Println("无法生成配对二维码：", err)
			return
		}
		fmt.Printf("\n签名配对二维码（60 秒单次有效，按 P 回车重新生成 / D 查看设备 / R 重扫 / Q 退出）:\n%s", bundle.TerminalQR)
		fmt.Printf("PAIR_URI %s\n", bundle.URI)
	}
	if auto {
		fmt.Println("已开启自动发现 · 当前账户的 Codex / Antigravity / DeepSeek Harness 历史。默认只读，写操作遵循逐设备 ACL。")
	}
	printPairQR()
	stop := make(chan struct{})
	defer close(stop)
	if auto {
		fmt.Println("正在发现会话，无需选择文件夹。自动刷新中，输入 R 回车立即重扫。")
		go h.scanLoop(loc, stop)
	}
	// WriteTimeout MUST be 0 so /v2/stream SSE is never killed at 32s; per-request deadlines are applied via ResponseController.
	srv := &http.Server{Handler: h, ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 0, IdleTimeout: 75 * time.Second, MaxHeaderBytes: 8192}
	go func() {
		s := bufio.NewScanner(os.Stdin)
		for s.Scan() {
			parts := strings.Fields(strings.TrimSpace(s.Text()))
			if len(parts) > 0 && strings.EqualFold(parts[0], "h") {
				if len(parts) == 1 {
					h.showSlots()
				} else if e := h.handoff(parts[1:]); e != nil {
					fmt.Println(e)
				} else if parts[1] == "0" {
					fmt.Println("交接已取消")
				} else {
					fmt.Println("交接已就绪，15 分钟有效")
				}
				continue
			}
			switch strings.ToLower(strings.TrimSpace(s.Text())) {
			case "q":
				srv.Close()
				return
			case "p":
				printPairQR()
			case "d":
				devs := h.devices.List()
				fmt.Printf("已配对设备数: %d\n", len(devs))
				for _, d := range devs {
					state := "active"
					if d.RevokedAtMs != nil {
						state = "revoked"
					}
					fmt.Printf("  %s  %s (%s, %s) [%s]\n", d.DeviceID, d.DeviceName, d.Platform, d.KeyAlg, state)
				}
			case "r":
				if h.lib != nil {
					select {
					case h.lib.wake <- struct{}{}:
					default:
					}
					fmt.Println("已请求重新扫描")
				}
			}
		}
	}()
	if e := srv.Serve(ln); !errors.Is(e, http.ErrServerClosed) {
		return e
	}
	return nil
}
func stdinIsTTY() bool {
	fi, err := os.Stdin.Stat()
	return err == nil && (fi.Mode()&os.ModeCharDevice) != 0
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--antigravity-hook" {
		hookInput(os.Stdin, os.Stdout)
		return
	}
	if e := run(); e != nil {
		fmt.Fprintln(os.Stderr, e)
		if stdinIsTTY() {
			fmt.Println("按回车退出")
			_, _ = bufio.NewReader(os.Stdin).ReadString('\n')
		}
		os.Exit(1)
	}
}
