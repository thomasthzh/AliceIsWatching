package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/klauspost/compress/zstd"
)

type testDeviceSigner struct {
	deviceID  string
	alg       string
	pubB64    string
	edPriv    ed25519.PrivateKey
	ecdsaPriv *ecdsa.PrivateKey
}

func newEd25519Signer(t *testing.T) *testDeviceSigner {
	t.Helper()
	pub, priv, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	return &testDeviceSigner{
		alg:    "ed25519",
		pubB64: base64.RawURLEncoding.EncodeToString(pub),
		edPriv: priv,
	}
}

func newP256Signer(t *testing.T) *testDeviceSigner {
	t.Helper()
	priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	spki, err := x509.MarshalPKIXPublicKey(&priv.PublicKey)
	if err != nil {
		t.Fatal(err)
	}
	return &testDeviceSigner{
		alg:       "ecdsa-p256",
		pubB64:    base64.RawURLEncoding.EncodeToString(spki),
		ecdsaPriv: priv,
	}
}

func (s *testDeviceSigner) signRequest(t *testing.T, req *http.Request, body []byte, tsOverride int64, nonceOverride string) {
	t.Helper()
	ts := time.Now().Unix()
	if tsOverride != 0 {
		ts = tsOverride
	}
	nonce := nonceOverride
	if nonce == "" {
		b := make([]byte, 16)
		_, _ = rand.Read(b)
		nonce = base64.RawURLEncoding.EncodeToString(b)
	}
	sum := sha256.Sum256(body)
	bodyHex := hex.EncodeToString(sum[:])
	tsStr := strconv.FormatInt(ts, 10)
	canon := CanonicalSigningString(req.Method, CanonicalPathAndQuery(req.URL), tsStr, nonce, bodyHex)
	var sigBytes []byte
	var err error
	if s.alg == "ed25519" {
		sigBytes = ed25519.Sign(s.edPriv, []byte(canon))
	} else {
		digest := sha256.Sum256([]byte(canon))
		sigBytes, err = ecdsa.SignASN1(rand.Reader, s.ecdsaPriv, digest[:])
		if err != nil {
			t.Fatal(err)
		}
	}
	req.Header.Set("X-AW-Device-Id", s.deviceID)
	req.Header.Set("X-AW-Timestamp", tsStr)
	req.Header.Set("X-AW-Nonce", nonce)
	req.Header.Set("X-AW-Body-SHA256", bodyHex)
	req.Header.Set("X-AW-Signature", base64.RawURLEncoding.EncodeToString(sigBytes))
}

func newTestV2Host(t *testing.T, projects ...*Project) (*Host, *httptest.Server) {
	t.Helper()
	dir := t.TempDir()
	h := &Host{
		projects:      projects,
		skipTailscale: true,
		serveOverride: &ServeStatus{
			TailscaleRunning: true,
			ServeActive:      true,
			FunnelActive:     false,
			DNSName:          "host-a.tailb8f499.ts.net",
			HTTPSUrl:         "https://host-a.tailb8f499.ts.net:8443",
		},
	}
	if err := h.InitV2(dir); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { h.CloseV2() })
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	return h, srv
}

func pairTestDevice(t *testing.T, h *Host, srv *httptest.Server, signer *testDeviceSigner, name string) PairResponse {
	t.Helper()
	bundle, err := h.pairing.CreatePairing("https://host-a.tailb8f499.ts.net:8443", 60*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	reqBody, _ := json.Marshal(PairRequest{
		Nonce:      bundle.Payload.N,
		DeviceName: name,
		Platform:   "android",
		KeyAlg:     signer.alg,
		PubKey:     signer.pubB64,
	})
	resp, err := http.Post(srv.URL+"/v2/pair", "application/json", bytes.NewReader(reqBody))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		b, _ := io.ReadAll(resp.Body)
		t.Fatalf("pair failed %d: %s", resp.StatusCode, b)
	}
	var out PairResponse
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		t.Fatal(err)
	}
	signer.deviceID = out.DeviceID
	return out
}

func TestV2GatewayLockConcurrency(t *testing.T) {
	dir := t.TempDir()
	const workers = 20
	var wins atomic.Int32
	var locked atomic.Int32
	var winnerLock *GatewayLock
	var mu sync.Mutex
	var wg sync.WaitGroup
	start := make(chan struct{})
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			<-start
			lk, err := AcquireGatewayLock(dir, "127.0.0.1:47821")
			if err == nil {
				wins.Add(1)
				mu.Lock()
				winnerLock = lk
				mu.Unlock()
			} else if errors.Is(err, ErrGatewayLocked) {
				locked.Add(1)
			} else {
				t.Errorf("unexpected lock error: %v", err)
			}
		}()
	}
	close(start)
	wg.Wait()
	if wins.Load() != 1 || locked.Load() != workers-1 {
		t.Fatalf("expected 1 winner and %d locked, got wins=%d locked=%d", workers-1, wins.Load(), locked.Load())
	}
	if err := winnerLock.Release(); err != nil {
		t.Fatal(err)
	}
	lk2, err := AcquireGatewayLock(dir, "127.0.0.1:47821")
	if err != nil {
		t.Fatalf("expected re-acquire after release: %v", err)
	}
	_ = lk2.Release()
}

func TestV2IdentityFailClosed(t *testing.T) {
	dir := t.TempDir()
	id1, err := LoadOrInitIdentity(dir)
	if err != nil {
		t.Fatal(err)
	}
	id2, err := LoadOrInitIdentity(dir)
	if err != nil || id1.MachineID != id2.MachineID {
		t.Fatalf("identity not persistent: %v", err)
	}
	// Corrupt JSON -> MUST fail closed, never regenerate.
	path := filepath.Join(dir, "identity.json")
	if err := os.WriteFile(path, []byte("{corrupted"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := LoadOrInitIdentity(dir); err == nil {
		t.Fatal("expected fail-closed error on corrupted identity.json")
	}
	// Fingerprint mismatch -> MUST fail closed.
	bad := *id1
	bad.MachineID = strings.Repeat("0", 64)
	b, _ := json.Marshal(bad)
	if err := os.WriteFile(path, b, 0600); err != nil {
		t.Fatal(err)
	}
	if _, err := LoadOrInitIdentity(dir); err == nil {
		t.Fatal("expected fail-closed error on machineId mismatch")
	}
}

func TestV2PairingConcurrencyAndQR(t *testing.T) {
	h, srv := newTestV2Host(t)
	bundle, err := h.pairing.CreatePairing("https://host-a.tailb8f499.ts.net:8443", 60*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	// Verify offline Ed25519 QR signature & canonical URI.
	parsed, err := VerifyPairURI(bundle.URI, time.Now())
	if err != nil {
		t.Fatalf("VerifyPairURI failed: %v", err)
	}
	if parsed.FP != h.identity.MachineID || parsed.U != "https://host-a.tailb8f499.ts.net:8443" {
		t.Fatalf("unexpected parsed payload: %+v", parsed)
	}
	if !strings.Contains(bundle.SVG, `<svg xmlns="http://www.w3.org/2000/svg"`) || !strings.Contains(bundle.SVG, `fill="#000000"`) {
		t.Fatal("invalid QR SVG output")
	}
	if len(bundle.TerminalQR) < 100 || bundle.Modules < 21 {
		t.Fatal("invalid terminal QR output")
	}
	// Tampering with URL invalidates Ed25519 signature.
	tampered := strings.Replace(bundle.URI, "host-a", "evil-a", 1)
	if _, err := VerifyPairURI(tampered, time.Now()); err == nil {
		t.Fatal("tampered URI passed verification")
	}

	// 20 concurrent POST /v2/pair with identical nonce -> exactly 1 winner, 19 409s.
	const conc = 20
	var okCount, conflictCount atomic.Int32
	var wg sync.WaitGroup
	start := make(chan struct{})
	for i := 0; i < conc; i++ {
		wg.Add(1)
		signer := newP256Signer(t)
		idx := i
		go func() {
			defer wg.Done()
			reqBody, _ := json.Marshal(PairRequest{
				Nonce:      bundle.Payload.N,
				DeviceName: fmt.Sprintf("Phone-%d", idx),
				Platform:   "android",
				KeyAlg:     signer.alg,
				PubKey:     signer.pubB64,
			})
			<-start
			resp, err := http.Post(srv.URL+"/v2/pair", "application/json", bytes.NewReader(reqBody))
			if err != nil {
				t.Errorf("post err: %v", err)
				return
			}
			defer resp.Body.Close()
			switch resp.StatusCode {
			case 200:
				okCount.Add(1)
			case 409:
				conflictCount.Add(1)
			default:
				b, _ := io.ReadAll(resp.Body)
				t.Errorf("unexpected status %d: %s", resp.StatusCode, b)
			}
		}()
	}
	close(start)
	wg.Wait()
	if okCount.Load() != 1 || conflictCount.Load() != conc-1 {
		t.Fatalf("expected 1 winner and %d conflicts, got ok=%d conflict=%d", conc-1, okCount.Load(), conflictCount.Load())
	}
	if len(h.devices.List()) != 1 {
		t.Fatalf("expected 1 persisted device, got %d", len(h.devices.List()))
	}

	// Expired nonce -> 410 nonce_expired.
	b2, err := h.pairing.CreatePairing("https://host-a.tailb8f499.ts.net:8443", 5*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	signer := newEd25519Signer(t)
	_, status, code, _ := h.pairing.Redeem(PairRequest{
		Nonce: b2.Payload.N, DeviceName: "Late", Platform: "android", KeyAlg: signer.alg, PubKey: signer.pubB64,
	}, time.Now().Add(2*time.Minute))
	if status != 410 || code != "nonce_expired" {
		t.Fatalf("expected 410 nonce_expired, got %d %s", status, code)
	}
}

func TestV2AuthSignaturesAndReplay(t *testing.T) {
	h, srv := newTestV2Host(t)
	ed := newEd25519Signer(t)
	ec := newP256Signer(t)
	pairTestDevice(t, h, srv, ed, "EdPhone")
	pairTestDevice(t, h, srv, ec, "P256Phone")

	for _, s := range []*testDeviceSigner{ed, ec} {
		req, _ := http.NewRequest("GET", srv.URL+"/v2/machine?b=2&a=1", nil)
		nonce := base64.RawURLEncoding.EncodeToString([]byte("0123456789abcdef_" + s.alg))
		s.signRequest(t, req, nil, 0, nonce)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		if resp.StatusCode != 200 || resp.Header.Get("X-AW-Server-Time-Ms") == "" {
			t.Fatalf("%s auth failed: %d", s.alg, resp.StatusCode)
		}
		resp.Body.Close()

		// Replay same nonce -> 401 replay_detected.
		req2, _ := http.NewRequest("GET", srv.URL+"/v2/machine?a=1&b=2", nil)
		s.signRequest(t, req2, nil, 0, nonce)
		resp2, _ := http.DefaultClient.Do(req2)
		b2, _ := io.ReadAll(resp2.Body)
		resp2.Body.Close()
		if resp2.StatusCode != 401 || !strings.Contains(string(b2), "replay_detected") {
			t.Fatalf("expected replay_detected, got %d %s", resp2.StatusCode, b2)
		}

		// Timestamp skew > 60s -> 401 timestamp_skew.
		req3, _ := http.NewRequest("GET", srv.URL+"/v2/machine", nil)
		s.signRequest(t, req3, nil, time.Now().Add(-120*time.Second).Unix(), "")
		resp3, _ := http.DefaultClient.Do(req3)
		b3, _ := io.ReadAll(resp3.Body)
		resp3.Body.Close()
		if resp3.StatusCode != 401 || !strings.Contains(string(b3), "timestamp_skew") {
			t.Fatalf("expected timestamp_skew, got %d %s", resp3.StatusCode, b3)
		}

		// Browser Origin header -> 403 origin_rejected.
		req4, _ := http.NewRequest("GET", srv.URL+"/v2/machine", nil)
		req4.Header.Set("Origin", "https://evil.example")
		s.signRequest(t, req4, nil, 0, "")
		resp4, _ := http.DefaultClient.Do(req4)
		resp4.Body.Close()
		if resp4.StatusCode != 403 {
			t.Fatalf("expected 403 for Origin, got %d", resp4.StatusCode)
		}
	}
}

func TestV2MultiMachineAndRevokeIsolation(t *testing.T) {
	// 3 machines x 2 phones = 6 pairs; revoke Phone A on Machine 1 -> 5/6 survive, SSE of Phone A on M1 severed.
	h1, s1 := newTestV2Host(t)
	h2, s2 := newTestV2Host(t)
	h3, s3 := newTestV2Host(t)

	pA1, pB1 := newP256Signer(t), newP256Signer(t)
	pA2, pB2 := newP256Signer(t), newP256Signer(t)
	pA3, pB3 := newP256Signer(t), newP256Signer(t)

	pairTestDevice(t, h1, s1, pA1, "PhoneA")
	pairTestDevice(t, h1, s1, pB1, "PhoneB")
	pairTestDevice(t, h2, s2, pA2, "PhoneA")
	pairTestDevice(t, h2, s2, pB2, "PhoneB")
	pairTestDevice(t, h3, s3, pA3, "PhoneA")
	pairTestDevice(t, h3, s3, pB3, "PhoneB")

	// Start active SSE stream for PhoneA on M1.
	ctxA, cancelA := context.WithCancel(context.Background())
	defer cancelA()
	sseReq, _ := http.NewRequestWithContext(ctxA, "GET", s1.URL+"/v2/stream?scope=summary", nil)
	pA1.signRequest(t, sseReq, nil, 0, "")
	sseResp, err := http.DefaultClient.Do(sseReq)
	if err != nil || sseResp.StatusCode != 200 {
		t.Fatalf("SSE open failed: %v", err)
	}
	sseClosed := make(chan struct{})
	go func() {
		defer close(sseClosed)
		_, _ = io.Copy(io.Discard, sseResp.Body)
		sseResp.Body.Close()
	}()

	// Non-admin phone cannot revoke devices (403).
	delBad, _ := http.NewRequest("DELETE", s1.URL+"/v2/devices/"+pA1.deviceID, nil)
	pB1.signRequest(t, delBad, nil, 0, "")
	respBad, _ := http.DefaultClient.Do(delBad)
	respBad.Body.Close()
	if respBad.StatusCode != 403 {
		t.Fatalf("expected 403 non-admin revoke, got %d", respBad.StatusCode)
	}

	// Local admin revokes PhoneA on M1; verify forwarded header spoofing is rejected first.
	spoof, _ := http.NewRequest("DELETE", s1.URL+"/v2/admin/devices/"+pA1.deviceID, nil)
	spoof.Header.Set("X-AW-Local-Admin", h1.localAdmin.token)
	spoof.Header.Set("X-Forwarded-For", "100.64.0.2")
	respSpoof, _ := http.DefaultClient.Do(spoof)
	respSpoof.Body.Close()
	if respSpoof.StatusCode != 401 {
		t.Fatalf("expected 401 when X-Forwarded-For present on local admin, got %d", respSpoof.StatusCode)
	}

	adminDel, _ := http.NewRequest("DELETE", s1.URL+"/v2/admin/devices/"+pA1.deviceID, nil)
	adminDel.Header.Set("X-AW-Local-Admin", h1.localAdmin.token)
	respDel, _ := http.DefaultClient.Do(adminDel)
	respDel.Body.Close()
	if respDel.StatusCode != 200 {
		t.Fatalf("expected 200 local admin revoke, got %d", respDel.StatusCode)
	}

	// PhoneA SSE stream on M1 must sever immediately.
	select {
	case <-sseClosed:
	case <-time.After(2 * time.Second):
		t.Fatal("revoked device SSE stream was not severed")
	}

	check := func(srv *httptest.Server, s *testDeviceSigner, want int) {
		t.Helper()
		req, _ := http.NewRequest("GET", srv.URL+"/v2/home", nil)
		s.signRequest(t, req, nil, 0, "")
		r, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		r.Body.Close()
		if r.StatusCode != want {
			t.Fatalf("expected %d got %d", want, r.StatusCode)
		}
	}
	check(s1, pA1, 401)
	check(s1, pB1, 200)
	check(s2, pA2, 200)
	check(s2, pB2, 200)
	check(s3, pA3, 200)
	check(s3, pB3, 200)
}

func TestV2IdempotencyReceiptsAndApprovals(t *testing.T) {
	p, l, _ := fixture(t, true)
	h, srv := newTestV2Host(t, p)
	phoneA := newP256Signer(t)
	phoneB := newP256Signer(t)
	pairTestDevice(t, h, srv, phoneA, "PhoneA")
	pairTestDevice(t, h, srv, phoneB, "PhoneB")

	// Honest evidence enforcement: queued/hook_claimed/approval_recorded can NEVER be executed.
	for _, ev := range []string{"queued", "hook_claimed", "approval_recorded", "agent_accepted", "turn_started"} {
		if err := ValidateReceiptEvidence("executed", ev, "t1", "e1"); err == nil {
			t.Fatalf("evidence %s wrongly allowed executed", ev)
		}
	}
	if err := ValidateReceiptEvidence("executed", "turn_completed", "", ""); err == nil {
		t.Fatal("executed without turnId/sourceEventId wrongly allowed")
	}
	if err := ValidateReceiptEvidence("executed", "turn_completed", "turn_1", "ev_1"); err != nil {
		t.Fatalf("valid execution evidence rejected: %v", err)
	}

	// Idempotent POST /v2/commands: replay same body -> 200; diff body -> 409 idempotency_conflict.
	cmdID := "cmd-11111111-2222-3333"
	sendCmd := func(text string) (*http.Response, []byte) {
		body, _ := json.Marshal(CommandRequest{
			CommandID: cmdID,
			MachineID: h.identity.MachineID,
			Agent:     "antigravity",
			SessionID: p.targets[l.key].ID,
			Action:    "send",
			Payload:   CommandPayload{Text: text},
		})
		req, _ := http.NewRequest("POST", srv.URL+"/v2/commands", bytes.NewReader(body))
		phoneA.signRequest(t, req, body, 0, "")
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		raw, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		return resp, raw
	}

	r1, b1 := sendCmd("check build")
	if r1.StatusCode != 200 || !strings.Contains(string(b1), `"state":"accepted"`) || !strings.Contains(string(b1), `"evidenceType":"queued"`) {
		t.Fatalf("unexpected first command response %d: %s", r1.StatusCode, b1)
	}
	r2, b2 := sendCmd("check build")
	if r2.StatusCode != 200 || !strings.Contains(string(b2), cmdID) {
		t.Fatalf("expected idempotent replay 200, got %d: %s", r2.StatusCode, b2)
	}
	r3, b3 := sendCmd("different payload")
	if r3.StatusCode != 409 || !strings.Contains(string(b3), "idempotency_conflict") {
		t.Fatalf("expected 409 idempotency_conflict, got %d: %s", r3.StatusCode, b3)
	}

	// PreInvocation hook claims FIFO -> receipt moves to accepted/hook_claimed (NEVER executed!).
	ev := Invocation{
		HookEventName:  "PreInvocation",
		ConversationID: p.targets[l.key].ID,
		TranscriptPath: l.path,
		WorkspacePaths: []string{p.Root},
	}
	msg, ack := h.delivery(ev)
	if ack == nil || len(msg["injectSteps"].([]object)) != 1 {
		t.Fatalf("AG hook claim failed: %+v", msg)
	}
	ack(true)
	recReq, _ := http.NewRequest("GET", srv.URL+"/v2/receipts/"+cmdID, nil)
	phoneA.signRequest(t, recReq, nil, 0, "")
	recResp, _ := http.DefaultClient.Do(recReq)
	recRaw, _ := io.ReadAll(recResp.Body)
	recResp.Body.Close()
	if recResp.StatusCode != 200 || !strings.Contains(string(recRaw), `"state":"accepted"`) || !strings.Contains(string(recRaw), `"evidenceType":"hook_claimed"`) {
		t.Fatalf("expected accepted/hook_claimed receipt, got %d: %s", recResp.StatusCode, recRaw)
	}

	// Dual-phone concurrent approval arbitration: 20 concurrent calls -> exactly 1 winner, 19 409 already_decided.
	appr, waiter, err := h.approvals.Create(h.identity.MachineID, "codex", "sess-1", "turn-99", "cv-abc", "Run go test", "go test ./...", p.Root, "medium", 2*time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	// Stale contentVersion rejected with 409 stale_approval.
	staleBody, _ := json.Marshal(ApprovalDecideRequest{
		CommandID: "apr-cmd-stale-0001", Decision: "approve", ContentVersion: "wrong", TurnID: appr.TurnID, ExpiresAtMs: appr.ExpiresAtMs,
	})
	staleReq, _ := http.NewRequest("POST", srv.URL+"/v2/approvals/"+appr.ApprovalID+"/decide", bytes.NewReader(staleBody))
	phoneA.signRequest(t, staleReq, staleBody, 0, "")
	staleResp, _ := http.DefaultClient.Do(staleReq)
	staleResp.Body.Close()
	if staleResp.StatusCode != 409 {
		t.Fatalf("expected 409 stale approval, got %d", staleResp.StatusCode)
	}

	var wins, losers atomic.Int32
	var wg sync.WaitGroup
	gate := make(chan struct{})
	for i := 0; i < 20; i++ {
		wg.Add(1)
		s := phoneA
		dec := "approve"
		if i%2 == 1 {
			s = phoneB
			dec = "deny"
		}
		idx := i
		go func() {
			defer wg.Done()
			body, _ := json.Marshal(ApprovalDecideRequest{
				CommandID:      fmt.Sprintf("apr-cmd-conc-%04d", idx),
				Decision:       dec,
				ContentVersion: appr.ContentVersion,
				TurnID:         appr.TurnID,
				ExpiresAtMs:    appr.ExpiresAtMs,
			})
			req, _ := http.NewRequest("POST", srv.URL+"/v2/approvals/"+appr.ApprovalID+"/decide", bytes.NewReader(body))
			s.signRequest(t, req, body, 0, "")
			<-gate
			resp, err := http.DefaultClient.Do(req)
			if err != nil {
				t.Errorf("decide err: %v", err)
				return
			}
			raw, _ := io.ReadAll(resp.Body)
			resp.Body.Close()
			if resp.StatusCode == 200 {
				if !strings.Contains(string(raw), `"evidenceType":"approval_recorded"`) || !strings.Contains(string(raw), `"state":"accepted"`) {
					t.Errorf("approval receipt not honest accepted/approval_recorded: %s", raw)
				}
				wins.Add(1)
			} else if resp.StatusCode == 409 && strings.Contains(string(raw), "already_decided") {
				losers.Add(1)
			} else {
				t.Errorf("unexpected approval status %d: %s", resp.StatusCode, raw)
			}
		}()
	}
	close(gate)
	wg.Wait()
	if wins.Load() != 1 || losers.Load() != 19 {
		t.Fatalf("expected 1 winner and 19 already_decided, got wins=%d losers=%d", wins.Load(), losers.Load())
	}
	select {
	case d := <-waiter:
		if d != "approve" && d != "deny" {
			t.Fatalf("bad waiter decision %q", d)
		}
	default:
		t.Fatal("expected decision on waiter channel")
	}
}

func TestV2SSEReplayGapResyncAndCoalescing(t *testing.T) {
	h, srv := newTestV2Host(t)
	phone := newP256Signer(t)
	pairTestDevice(t, h, srv, phone, "StreamPhone")

	// Emit 3 focus events before subscribing.
	e1 := h.hub.Publish("focus", "codex", "s1", "delta", map[string]any{"textDelta": "A"})
	h.hub.Publish("focus", "codex", "s1", "delta", map[string]any{"textDelta": "B"})
	h.hub.Publish("focus", "codex", "s1", "delta", map[string]any{"textDelta": "C"})

	// Reconnect from e1 -> must replay exact B and C (zero dup, zero gap).
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, "GET", srv.URL+"/v2/stream?scope=focus&agent=codex&sessionId=s1", nil)
	req.Header.Set("Last-Event-ID", e1.Epoch+":"+e1.Seq+":"+e1.ScopeSeq)
	phone.signRequest(t, req, nil, 0, "")
	resp, err := http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("SSE replay connect failed: %v", err)
	}
	sc := bufio.NewScanner(resp.Body)
	var got []string
	for sc.Scan() {
		line := sc.Text()
		if strings.HasPrefix(line, "data: ") {
			got = append(got, strings.TrimPrefix(line, "data: "))
			if len(got) == 2 {
				cancel()
				break
			}
		}
	}
	resp.Body.Close()
	if len(got) != 2 || !strings.Contains(got[0], `"textDelta":"B"`) || !strings.Contains(got[1], `"textDelta":"C"`) {
		t.Fatalf("unexpected replay events: %v", got)
	}

	// Epoch mismatch -> must emit snapshot_required.
	ctx2, cancel2 := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel2()
	req2, _ := http.NewRequestWithContext(ctx2, "GET", srv.URL+"/v2/stream?scope=summary", nil)
	req2.Header.Set("Last-Event-ID", "999999:1:1")
	phone.signRequest(t, req2, nil, 0, "")
	resp2, err := http.DefaultClient.Do(req2)
	if err != nil {
		t.Fatal(err)
	}
	sc2 := bufio.NewScanner(resp2.Body)
	foundSnap := false
	for sc2.Scan() {
		if strings.Contains(sc2.Text(), `"type":"snapshot_required"`) && strings.Contains(sc2.Text(), `"epoch_mismatch"`) {
			foundSnap = true
			cancel2()
			break
		}
	}
	resp2.Body.Close()
	if !foundSnap {
		t.Fatal("expected snapshot_required on epoch mismatch")
	}

	// Delta coalescing: first delta immediate, rapid subsequent coalesced & flushed before approval.
	beforeSeq := h.hub.seq
	h.hub.PublishDelta("codex", "s2", "item1", "att1", 0, "first-")
	h.hub.PublishDelta("codex", "s2", "item1", "att1", 0, "part2-")
	h.hub.PublishDelta("codex", "s2", "item1", "att1", 0, "part3")
	h.hub.Publish("focus", "codex", "s2", "approval", map[string]any{"approvalId": "apr_test"})
	if h.hub.seq != beforeSeq+3 { // first delta + coalesced (part2-+part3) + approval
		t.Fatalf("expected 3 events (first + coalesced + approval), got %d", h.hub.seq-beforeSeq)
	}
}

func TestV2CodexResolverAndTailscale(t *testing.T) {
	// Highest version selection + skipping missing codex.exe + ignoring CodexPrimaryRuntime.
	entries := []codexPkgEntry{
		{name: "OpenAI.CodexPrimaryRuntime.v26-1221_26.1221.0.0_x64__3k8sg", rootFolder: `C:\Fake\Runtime`},
		{name: "OpenAI.Codex_26.1000.1.0_x64__2p2nqsd0c76g0", rootFolder: `C:\Fake\Old`},
		{name: "OpenAI.Codex_26.1218.6710.0_x64__2p2nqsd0c76g0", rootFolder: `C:\Fake\New`},
		{name: "OpenAI.Codex_27.0.0.1_x64__2p2nqsd0c76g0", rootFolder: `C:\Fake\Missing`},
	}
	best, ok := selectBestCodexPackage(entries, func(p string) bool {
		return strings.Contains(p, "Old") || strings.Contains(p, "New")
	})
	if !ok || !strings.Contains(best, "New") || !strings.HasSuffix(best, filepath.Join("app", "resources", "codex.exe")) {
		t.Fatalf("wrong best codex package: ok=%v path=%q", ok, best)
	}

	// CODEX_PATH env override precedence.
	fakeBin := filepath.Join(t.TempDir(), "codex-custom.exe")
	_ = os.WriteFile(fakeBin, []byte("stub"), 0600)
	t.Setenv("CODEX_PATH", fakeBin)
	got, ok := resolveCodexBinary()
	if !ok || got != fakeBin {
		t.Fatalf("expected CODEX_PATH override %q, got %q (ok=%v)", fakeBin, got, ok)
	}

	// Tailscale status & serve JSON parser (CertDomains, trailing dot strip, Funnel detection).
	statusJSON := []byte(`{"BackendState":"Running","CertDomains":["thzh-270kp.tailb8f499.ts.net"],"Self":{"DNSName":"thzh-270kp.tailb8f499.ts.net.","Online":true}}`)
	serveJSON := []byte(`{"AllowFunnel":{"thzh-270kp.tailb8f499.ts.net:443":true},"Web":{"thzh-270kp.tailb8f499.ts.net:8443":{"Handlers":{"/":{"Proxy":"http://127.0.0.1:47821"}}}}}`)
	st := ParseTailscaleStatus(statusJSON, serveJSON)
	if !st.TailscaleRunning || !st.ServeActive || !st.FunnelActive || st.DNSName != "thzh-270kp.tailb8f499.ts.net" || st.HTTPSUrl != "https://thzh-270kp.tailb8f499.ts.net:8443" {
		t.Fatalf("unexpected tailscale parse result: %+v", st)
	}
}

func TestV2DSHHalfFrameMixedAndBridgeLease(t *testing.T) {
	dir := t.TempDir()
	zpath := filepath.Join(dir, "session.v4.jsonl.zstd")
	enc, err := zstd.NewWriter(nil, zstd.WithEncoderConcurrency(1))
	if err != nil {
		t.Fatal(err)
	}
	defer enc.Close()

	var buf bytes.Buffer
	writeFrame := func(obj object) {
		b, _ := json.Marshal(obj)
		b = append(b, '\n')
		buf.Write(enc.EncodeAll(b, nil))
	}
	writeFrame(object{"type": "session", "version": 4, "id": "dsh-sess-1", "cwd": dir})
	writeFrame(object{"type": "user/message", "time": 1766700001000, "data": object{
		"turn": 1, "role": "user", "source": object{"kind": "injected-context"},
		"content": []object{{"type": "text", "text": "system context"}},
	}})
	writeFrame(object{"type": "user/message", "time": 1766700002000, "data": object{
		"turn": 1, "role": "user", "source": object{"kind": "user"},
		"content": []object{{"type": "text", "text": "run checks"}},
	}})
	// Mixed text + tool-call in same assistant message!
	writeFrame(object{"type": "assistant/message", "time": 1766700003000, "data": object{
		"turn": 1,
		"message": object{
			"role":   "assistant",
			"source": object{"kind": "model", "model": "deepseek-v4"},
			"content": []object{
				{"type": "text", "text": "Let me run the test suite."},
				{"type": "tool-call", "name": "run_command", "callId": "call_1"},
			},
		},
	}})
	// Both success AND failure tool results with exitCode!
	writeFrame(object{"type": "tool/result", "time": 1766700004000, "data": object{
		"turn": 1, "name": "run_command", "callId": "call_1", "exitCode": 0,
		"message": object{"role": "tool", "isError": false, "content": []object{{"type": "text", "text": "PASS"}}},
	}})
	writeFrame(object{"type": "tool/result", "time": 1766700005000, "data": object{
		"turn": 1, "name": "run_command", "callId": "call_2", "exitCode": 2,
		"message": object{"role": "tool", "isError": true, "content": []object{{"type": "text", "text": "FAIL"}}},
	}})

	// Append a truncated half-frame at the tail to verify half-frame safe decoding!
	lastFrame := enc.EncodeAll([]byte(`{"type":"user/message","data":{"role":"user","source":{"kind":"user"},"content":[{"type":"text","text":"half-frame-truncated"}]}}`+"\n"), nil)
	buf.Write(lastFrame[:len(lastFrame)/2])

	if err := os.WriteFile(zpath, buf.Bytes(), 0600); err != nil {
		t.Fatal(err)
	}
	l := openLog(zpath, "0-0")
	hist, _, err := l.readV2History(strings.Repeat("a", 64), "dsh", "dsh-sess-1", -1, 32)
	if err != nil {
		t.Fatalf("half-frame Zstd readV2History failed: %v", err)
	}
	// Expect 6 blocks: system injection, user msg, assistant markdown, tool_call, tool_result(ok, exit 0), tool_result(err, exit 2).
	if len(hist.Blocks) != 6 {
		t.Fatalf("expected 6 rich DSH blocks, got %d: %+v", len(hist.Blocks), hist.Blocks)
	}
	if hist.Blocks[0].InjectionSource != "system" || hist.Blocks[1].InjectionSource != "user" {
		t.Fatalf("injectionSource not preserved: %+v %+v", hist.Blocks[0], hist.Blocks[1])
	}
	if hist.Blocks[2].Kind != "markdown" || hist.Blocks[3].Kind != "tool_call" || hist.Blocks[3].ToolName != "run_command" {
		t.Fatalf("mixed text+tool_call not preserved: %+v %+v", hist.Blocks[2], hist.Blocks[3])
	}
	if hist.Blocks[4].ToolSuccess == nil || !*hist.Blocks[4].ToolSuccess || hist.Blocks[4].ExitCode == nil || *hist.Blocks[4].ExitCode != 0 {
		t.Fatalf("success tool_result missing exitCode 0: %+v", hist.Blocks[4])
	}
	if hist.Blocks[5].ToolSuccess == nil || *hist.Blocks[5].ToolSuccess || hist.Blocks[5].ExitCode == nil || *hist.Blocks[5].ExitCode != 2 {
		t.Fatalf("error tool_result missing exitCode 2: %+v", hist.Blocks[5])
	}

	// Tier-1 DSH bridge mock & lease revocation test.
	bridgeSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer secret-bridge" {
			w.WriteHeader(401)
			return
		}
		_ = json.NewEncoder(w).Encode(dshDispatchResult{
			Accepted:      true,
			State:         "accepted",
			EvidenceType:  "queued",
			TurnID:        "turn_2",
			SourceEventID: "dsh_ev_1",
		})
	}))
	defer bridgeSrv.Close()

	h, _ := newTestV2Host(t)
	if err := h.dshBridge.Configure(&DSHBridgeConfig{
		URL:            bridgeSrv.URL,
		Token:          "secret-bridge",
		LeaseID:        "lease-1",
		LeaseExpiresMs: time.Now().Add(time.Minute).UnixMilli(),
	}); err != nil {
		t.Fatal(err)
	}
	state, caps, _, _ := h.dshBridge.Refresh()
	if state != "live-connected" || !containsStr(caps, "steer") || !containsStr(caps, "queue") {
		t.Fatalf("expected live-connected DSH caps, got %s %v", state, caps)
	}
	res, err := h.dshBridge.Dispatch(context.Background(), "dsh-sess-1", "queue", "cmd-dsh-1234", map[string]any{"text": "next"})
	if err != nil || res.State != "accepted" || res.EvidenceType != "queued" {
		t.Fatalf("unexpected DSH dispatch result: %+v err=%v", res, err)
	}
	// Closing bridge server & dropping lease immediately revokes write caps.
	bridgeSrv.Close()
	_, _ = h.dshBridge.Dispatch(context.Background(), "dsh-sess-1", "send", "cmd-dsh-5678", map[string]any{"text": "hi"})
	state2, caps2, _, _ := h.dshBridge.Refresh()
	if state2 != "history-only" || len(caps2) != 1 || caps2[0] != "read" {
		t.Fatalf("expected immediate lease revocation to history-only, got %s %v", state2, caps2)
	}
}

func TestV2ArtifactsAGHookAndAnnotations(t *testing.T) {
	p, l, _ := fixture(t, true)
	artDir := filepath.Dir(filepath.Dir(filepath.Dir(l.path)))
	taskPath := filepath.Join(artDir, "task.md")
	if err := os.WriteFile(taskPath, []byte("# Plan\n- [ ] Verify v2\n"), 0600); err != nil {
		t.Fatal(err)
	}
	h, srv := newTestV2Host(t, p)
	phone := newP256Signer(t)
	pairTestDevice(t, h, srv, phone, "ArtPhone")

	// Fetch focused session snapshot to discover server-mapped artifactId.
	snapReq, _ := http.NewRequest("GET", srv.URL+"/v2/sessions/antigravity/"+p.targets[l.key].ID+"/snapshot", nil)
	phone.signRequest(t, snapReq, nil, 0, "")
	snapResp, err := http.DefaultClient.Do(snapReq)
	if err != nil || snapResp.StatusCode != 200 {
		t.Fatalf("snapshot failed: %v %d", err, snapResp.StatusCode)
	}
	var snap SessionSnapshot
	_ = json.NewDecoder(snapResp.Body).Decode(&snap)
	snapResp.Body.Close()
	if len(snap.Artifacts) != 1 || snap.Artifacts[0].Name != "task.md" || !snap.Session.HasTaskBadge {
		t.Fatalf("missing task.md artifact or badge: %+v", snap)
	}
	art := snap.Artifacts[0]

	// Read artifact strictly via opaque artifactId.
	artReq, _ := http.NewRequest("GET", srv.URL+"/v2/artifacts/"+art.ArtifactID, nil)
	phone.signRequest(t, artReq, nil, 0, "")
	artResp, _ := http.DefaultClient.Do(artReq)
	artBody, _ := io.ReadAll(artResp.Body)
	artResp.Body.Close()
	if artResp.StatusCode != 200 || !strings.Contains(string(artBody), "Verify v2") {
		t.Fatalf("artifact read failed %d: %s", artResp.StatusCode, artBody)
	}

	// Versioned annotation succeeds on matching version.
	cmdBody, _ := json.Marshal(CommandRequest{
		CommandID: "ann-cmd-11111111",
		MachineID: h.identity.MachineID,
		Agent:     "antigravity",
		SessionID: p.targets[l.key].ID,
		Action:    "annotate",
		Payload: CommandPayload{
			ArtifactID: art.ArtifactID,
			Version:    art.Version,
			ByteRange:  &ByteRange{Start: 0, End: 6},
			Quote:      "# Plan",
			Comment:    "Looks great",
		},
	})
	cReq, _ := http.NewRequest("POST", srv.URL+"/v2/commands", bytes.NewReader(cmdBody))
	phone.signRequest(t, cReq, cmdBody, 0, "")
	cResp, _ := http.DefaultClient.Do(cReq)
	cRaw, _ := io.ReadAll(cResp.Body)
	cResp.Body.Close()
	if cResp.StatusCode != 200 || !strings.Contains(string(cRaw), `"state":"executed"`) || !strings.Contains(string(cRaw), `"evidenceType":"artifact_written"`) {
		t.Fatalf("annotation failed %d: %s", cResp.StatusCode, cRaw)
	}

	// Mutate task.md -> annotation with stale version MUST return 409 version_conflict!
	_ = os.WriteFile(taskPath, []byte("# Plan Updated\n- [x] Done\n"), 0600)
	staleBody, _ := json.Marshal(CommandRequest{
		CommandID: "ann-cmd-22222222",
		MachineID: h.identity.MachineID,
		Agent:     "antigravity",
		SessionID: p.targets[l.key].ID,
		Action:    "annotate",
		Payload: CommandPayload{
			ArtifactID: art.ArtifactID,
			Version:    art.Version,
			ByteRange:  &ByteRange{Start: 0, End: 6},
			Quote:      "# Plan",
			Comment:    "Stale comment",
		},
	})
	sReq, _ := http.NewRequest("POST", srv.URL+"/v2/commands", bytes.NewReader(staleBody))
	phone.signRequest(t, sReq, staleBody, 0, "")
	sResp, _ := http.DefaultClient.Do(sReq)
	sRaw, _ := io.ReadAll(sResp.Body)
	sResp.Body.Close()
	if sResp.StatusCode != 409 || !strings.Contains(string(sRaw), "version_conflict") {
		t.Fatalf("expected 409 version_conflict, got %d: %s", sResp.StatusCode, sRaw)
	}

	// MergeAGHooksJSON preserves existing hooks cleanly.
	merged, err := MergeAGHooksJSON([]byte(`{"hooks":{"PreInvocation":[{"name":"other","command":"echo"}]}}`), `C:\Alice\AliceIsWatchingHost.exe`)
	if err != nil || !strings.Contains(string(merged), `"other"`) || !strings.Contains(string(merged), `"alice-is-watching-v2"`) {
		t.Fatalf("MergeAGHooksJSON failed: %v %s", err, merged)
	}

	// NumberedDiff parses authoritative old/new line numbers and empty state.
	diff := ParseNumberedDiff("/repo", "main.go", "@@ -10,2 +10,3 @@\n line10\n-old11\n+new11\n+new12\n", 100)
	if diff.IsEmpty || diff.AddedLines != 2 || diff.RemovedLines != 1 || len(diff.Hunks) != 1 || *diff.Hunks[0].Lines[1].OldLine != 11 || *diff.Hunks[0].Lines[2].NewLine != 11 {
		t.Fatalf("unexpected NumberedDiff: %+v", diff)
	}
	emptyDiff := ParseNumberedDiff("/repo", "main.go", "   ", 100)
	if !emptyDiff.IsEmpty {
		t.Fatal("expected empty diff")
	}
}

func TestV2LegacyV1DisabledAndAdminSocket(t *testing.T) {
	h, srv := newTestV2Host(t)

	// /v1/pair returns 410 Gone.
	resp, err := http.Post(srv.URL+"/v1/pair", "application/json", strings.NewReader(`{"code":"123456789012"}`))
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 410 || !strings.Contains(string(raw), "v1_pair_disabled") {
		t.Fatalf("expected 410 v1_pair_disabled, got %d: %s", resp.StatusCode, raw)
	}

	// /v2/health is public minimal.
	hResp, err := http.Get(srv.URL + "/v2/health")
	if err != nil {
		t.Fatal(err)
	}
	hRaw, _ := io.ReadAll(hResp.Body)
	hResp.Body.Close()
	if hResp.StatusCode != 200 || !strings.Contains(string(hRaw), `"protocol":"v2"`) || strings.Contains(string(hRaw), h.identity.MachineID) {
		t.Fatalf("unexpected /v2/health: %d %s", hResp.StatusCode, hRaw)
	}

	// Local admin Unix socket works for Cordis plugin #10 IPC.
	if err := h.StartAdminSocket(); err != nil {
		t.Fatalf("StartAdminSocket failed: %v", err)
	}
	conn, err := net.DialTimeout("unix", filepath.Join(h.dataDir, "admin.sock"), 2*time.Second)
	if err != nil {
		t.Fatalf("dial admin.sock failed: %v", err)
	}
	defer conn.Close()
	_, _ = conn.Write([]byte(`{"action":"pair_uri","baseUrl":"https://host-a.tailb8f499.ts.net:8443"}` + "\n"))
	line, err := bufio.NewReader(conn).ReadString('\n')
	if err != nil || !strings.Contains(line, `"ok":true`) || !strings.Contains(line, `alicewatch://pair?`) {
		t.Fatalf("unexpected admin.sock response: err=%v line=%s", err, line)
	}
}
