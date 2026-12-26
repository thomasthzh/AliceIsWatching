package main

import (
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"runtime"
	"slices"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	emptyBodySHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
	authWindowSec   = 60
	replayTTLSec    = 150
)

// HostIdentity holds the persistent Ed25519 identity at ~/.alice-watching/identity.json.
type HostIdentity struct {
	Version     int    `json:"version"`
	Alg         string `json:"alg"`
	MachineID   string `json:"machineId"`
	PubKey      string `json:"pubKey"`
	PrivKey     string `json:"privKey"`
	Alias       string `json:"alias"`
	CreatedAtMs int64  `json:"createdAtMs"`

	pub  ed25519.PublicKey
	priv ed25519.PrivateKey
}

type DeviceACL struct {
	Agents           []string `json:"agents"`
	SessionAllowlist []string `json:"sessionAllowlist"`
	AllowWrite       bool     `json:"allowWrite"`
	AllowApprove     bool     `json:"allowApprove"`
	AllowDeviceAdmin bool     `json:"allowDeviceAdmin"`
}

type DeviceRecord struct {
	DeviceID     string    `json:"deviceId"`
	DeviceName   string    `json:"deviceName"`
	Platform     string    `json:"platform"`
	KeyAlg       string    `json:"keyAlg"`
	PubKey       string    `json:"pubKey"`
	ACL          DeviceACL `json:"acl"`
	PairedAtMs   int64     `json:"pairedAtMs"`
	LastSeenAtMs int64     `json:"lastSeenAtMs,omitempty"`
	RevokedAtMs  *int64    `json:"revokedAtMs"`

	edPub    ed25519.PublicKey
	ecdsaPub *ecdsa.PublicKey
}

func defaultDeviceACL() DeviceACL {
	return DeviceACL{
		Agents:           []string{"codex", "antigravity", "dsh"},
		SessionAllowlist: []string{"*"},
		AllowWrite:       true,
		AllowApprove:     true,
		AllowDeviceAdmin: false,
	}
}

func (d *DeviceRecord) canAccessAgent(agent string) bool {
	if d == nil {
		return false
	}
	a := strings.ToLower(strings.TrimSpace(agent))
	return slices.Contains(d.ACL.Agents, a)
}

func (d *DeviceRecord) canAccessSession(sessionID string) bool {
	if d == nil {
		return false
	}
	if slices.Contains(d.ACL.SessionAllowlist, "*") {
		return true
	}
	return slices.Contains(d.ACL.SessionAllowlist, sessionID)
}

func watchingDataDir() (string, error) {
	if override := strings.TrimSpace(os.Getenv("ALICE_WATCHING_HOME")); override != "" {
		abs, err := filepath.Abs(override)
		if err != nil {
			return "", err
		}
		return abs, nil
	}
	home, err := os.UserHomeDir()
	if err != nil || home == "" {
		return "", errors.New("cannot resolve user home directory")
	}
	return filepath.Join(home, ".alice-watching"), nil
}

func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(dir, ".tmp-*")
	if err != nil {
		return err
	}
	tmpName := tmp.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tmpName)
		}
	}()
	if runtime.GOOS != "windows" {
		_ = tmp.Chmod(perm)
	}
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Rename(tmpName, path); err != nil {
		// On Windows, os.Rename may fail if target exists and is briefly held;
		// retry once after short pause if needed.
		if runtime.GOOS == "windows" {
			time.Sleep(10 * time.Millisecond)
			if err2 := os.Rename(tmpName, path); err2 == nil {
				cleanup = false
				return nil
			}
		}
		return err
	}
	cleanup = false
	return nil
}

func currentOSType() string {
	switch runtime.GOOS {
	case "windows":
		return "win"
	case "darwin":
		return "mac"
	default:
		return "lin"
	}
}

func defaultMachineAlias() string {
	if host, err := os.Hostname(); err == nil && strings.TrimSpace(host) != "" {
		return brief(strings.TrimSpace(host), 64)
	}
	return "alice-host"
}

// LoadOrInitIdentity loads ~/.alice-watching/identity.json or generates a new
// persistent Ed25519 identity on first launch.
//
// FAIL-CLOSED: If identity.json exists and fails parsing, key validation, or
// fingerprint verification, this returns an error and NEVER regenerates it.
func LoadOrInitIdentity(dir string) (*HostIdentity, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, fmt.Errorf("create data dir: %w", err)
	}
	path := filepath.Join(dir, "identity.json")
	raw, err := os.ReadFile(path)
	if err != nil {
		if !os.IsNotExist(err) {
			return nil, fmt.Errorf("identity.json unreadable (fail-closed): %w", err)
		}
		pub, priv, genErr := ed25519.GenerateKey(rand.Reader)
		if genErr != nil {
			return nil, fmt.Errorf("generate Ed25519 identity: %w", genErr)
		}
		sum := sha256.Sum256(pub)
		id := &HostIdentity{
			Version:     2,
			Alg:         "ed25519",
			MachineID:   hex.EncodeToString(sum[:]),
			PubKey:      base64.RawURLEncoding.EncodeToString(pub),
			PrivKey:     base64.RawURLEncoding.EncodeToString(priv),
			Alias:       defaultMachineAlias(),
			CreatedAtMs: time.Now().UnixMilli(),
			pub:         pub,
			priv:        priv,
		}
		encoded, _ := json.MarshalIndent(id, "", "  ")
		if err := writeFileAtomic(path, append(encoded, '\n'), 0600); err != nil {
			return nil, fmt.Errorf("persist identity.json: %w", err)
		}
		return id, nil
	}
	var id HostIdentity
	if err := json.Unmarshal(raw, &id); err != nil {
		return nil, errors.New("identity.json corrupted (fail-closed: refusing to regenerate)")
	}
	if id.Version != 2 || id.Alg != "ed25519" {
		return nil, errors.New("identity.json unsupported version or algorithm (fail-closed)")
	}
	pubBytes, err1 := base64.RawURLEncoding.DecodeString(id.PubKey)
	privBytes, err2 := base64.RawURLEncoding.DecodeString(id.PrivKey)
	if err1 != nil || err2 != nil || len(pubBytes) != ed25519.PublicKeySize || len(privBytes) != ed25519.PrivateKeySize {
		return nil, errors.New("identity.json invalid key length or encoding (fail-closed)")
	}
	priv := ed25519.PrivateKey(privBytes)
	derivedPub := priv.Public().(ed25519.PublicKey)
	if subtle.ConstantTimeCompare(derivedPub, pubBytes) != 1 {
		return nil, errors.New("identity.json public/private key mismatch (fail-closed)")
	}
	sum := sha256.Sum256(pubBytes)
	expectedID := hex.EncodeToString(sum[:])
	if id.MachineID != expectedID {
		return nil, errors.New("identity.json machineId fingerprint mismatch (fail-closed)")
	}
	if strings.TrimSpace(id.Alias) == "" {
		id.Alias = defaultMachineAlias()
	}
	id.pub = ed25519.PublicKey(pubBytes)
	id.priv = priv
	return &id, nil
}

func (id *HostIdentity) ShortID() string {
	if id == nil || len(id.MachineID) < 12 {
		return "unknown"
	}
	return id.MachineID[:12]
}

// DeviceRegistry manages ~/.alice-watching/devices.json and per-device replay windows.
type DeviceRegistry struct {
	mu       sync.Mutex
	path     string
	devices  map[string]*DeviceRecord
	replays  map[string]map[string]int64 // deviceId -> nonce -> expiresAtUnixSec
	onRevoke func(deviceID string)
}

type devicesFile struct {
	Version int             `json:"version"`
	Devices []*DeviceRecord `json:"devices"`
}

func parseDevicePubKey(alg, encoded string) (ed25519.PublicKey, *ecdsa.PublicKey, error) {
	raw, err := base64.RawURLEncoding.DecodeString(encoded)
	if err != nil {
		return nil, nil, errors.New("invalid base64url public key")
	}
	switch alg {
	case "ed25519":
		if len(raw) != ed25519.PublicKeySize {
			return nil, nil, errors.New("ed25519 public key must be 32 bytes")
		}
		return ed25519.PublicKey(raw), nil, nil
	case "ecdsa-p256":
		parsed, err := x509.ParsePKIXPublicKey(raw)
		if err != nil {
			return nil, nil, errors.New("ecdsa-p256 public key must be valid SPKI DER")
		}
		ecPub, ok := parsed.(*ecdsa.PublicKey)
		if !ok || ecPub.Curve != elliptic.P256() {
			return nil, nil, errors.New("ecdsa public key must use P-256 curve")
		}
		return nil, ecPub, nil
	default:
		return nil, nil, errors.New("unsupported keyAlg")
	}
}

func LoadDeviceRegistry(dir string, onRevoke func(string)) (*DeviceRegistry, error) {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return nil, err
	}
	path := filepath.Join(dir, "devices.json")
	reg := &DeviceRegistry{
		path:     path,
		devices:  map[string]*DeviceRecord{},
		replays:  map[string]map[string]int64{},
		onRevoke: onRevoke,
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return reg, nil
		}
		return nil, fmt.Errorf("read devices.json: %w", err)
	}
	var df devicesFile
	if err := json.Unmarshal(raw, &df); err != nil {
		return nil, errors.New("devices.json corrupted (fail-closed)")
	}
	for _, d := range df.Devices {
		if d == nil || d.DeviceID == "" {
			continue
		}
		edPub, ecPub, err := parseDevicePubKey(d.KeyAlg, d.PubKey)
		if err != nil {
			return nil, fmt.Errorf("devices.json invalid key for %s: %w", d.DeviceID, err)
		}
		d.edPub = edPub
		d.ecdsaPub = ecPub
		reg.devices[d.DeviceID] = d
	}
	return reg, nil
}

func (r *DeviceRegistry) persistLocked() error {
	list := make([]*DeviceRecord, 0, len(r.devices))
	for _, d := range r.devices {
		list = append(list, d)
	}
	sort.Slice(list, func(i, j int) bool { return list[i].PairedAtMs < list[j].PairedAtMs })
	encoded, err := json.MarshalIndent(devicesFile{Version: 2, Devices: list}, "", "  ")
	if err != nil {
		return err
	}
	return writeFileAtomic(r.path, append(encoded, '\n'), 0600)
}

func generateDeviceID() (string, error) {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return "dev_" + hex.EncodeToString(b), nil
}

// RegisterDevice atomically adds a new device (never overwriting existing devices)
// and flushes devices.json via atomic rename + fsync.
func (r *DeviceRegistry) RegisterDevice(name, platform, keyAlg, pubKey string, acl DeviceACL) (*DeviceRecord, error) {
	edPub, ecPub, err := parseDevicePubKey(keyAlg, pubKey)
	if err != nil {
		return nil, err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	id, err := generateDeviceID()
	if err != nil {
		return nil, err
	}
	nowMs := time.Now().UnixMilli()
	rec := &DeviceRecord{
		DeviceID:     id,
		DeviceName:   brief(strings.TrimSpace(name), 64),
		Platform:     platform,
		KeyAlg:       keyAlg,
		PubKey:       pubKey,
		ACL:          acl,
		PairedAtMs:   nowMs,
		LastSeenAtMs: nowMs,
		RevokedAtMs:  nil,
		edPub:        edPub,
		ecdsaPub:     ecPub,
	}
	r.devices[id] = rec
	if err := r.persistLocked(); err != nil {
		delete(r.devices, id)
		return nil, err
	}
	cp := *rec
	return &cp, nil
}

func (r *DeviceRegistry) List() []DeviceRecord {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]DeviceRecord, 0, len(r.devices))
	for _, d := range r.devices {
		out = append(out, *d)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].PairedAtMs < out[j].PairedAtMs })
	return out
}

func (r *DeviceRegistry) Revoke(deviceID string) (bool, error) {
	r.mu.Lock()
	d, ok := r.devices[deviceID]
	if !ok {
		r.mu.Unlock()
		return false, nil
	}
	now := time.Now().UnixMilli()
	prev := d.RevokedAtMs
	d.RevokedAtMs = &now
	if err := r.persistLocked(); err != nil {
		d.RevokedAtMs = prev
		r.mu.Unlock()
		return false, err
	}
	delete(r.replays, deviceID)
	cb := r.onRevoke
	r.mu.Unlock()
	if cb != nil {
		cb(deviceID)
	}
	return true, nil
}

// CanonicalPathAndQuery produces the exact canonical signing target defined in PROTOCOL_V2.md §3.
func CanonicalPathAndQuery(u *url.URL) string {
	path := u.EscapedPath()
	if path == "" {
		path = "/"
	}
	rawQuery := u.RawQuery
	if rawQuery == "" {
		return path
	}
	vals, err := url.ParseQuery(rawQuery)
	if err != nil || len(vals) == 0 {
		return path
	}
	keys := make([]string, 0, len(vals))
	for k := range vals {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var sb strings.Builder
	sb.WriteString(path)
	sb.WriteByte('?')
	first := true
	for _, k := range keys {
		vs := append([]string(nil), vals[k]...)
		sort.Strings(vs)
		ek := url.QueryEscape(k)
		for _, v := range vs {
			if !first {
				sb.WriteByte('&')
			}
			first = false
			sb.WriteString(ek)
			sb.WriteByte('=')
			sb.WriteString(url.QueryEscape(v))
		}
	}
	return sb.String()
}

// CanonicalSigningString builds the UTF-8 LF-separated payload signed by devices.
func CanonicalSigningString(method, pathAndQuery, ts, nonce, bodySHA256 string) string {
	return "alicewatch-req-v2\n" +
		strings.ToUpper(method) + "\n" +
		pathAndQuery + "\n" +
		ts + "\n" +
		nonce + "\n" +
		bodySHA256
}

// Authenticate verifies standard v2 request signature + anti-replay headers.
func (r *DeviceRegistry) Authenticate(req *http.Request, rawBody []byte, now time.Time) (*DeviceRecord, string, string) {
	devID := strings.TrimSpace(req.Header.Get("X-AW-Device-Id"))
	tsStr := strings.TrimSpace(req.Header.Get("X-AW-Timestamp"))
	nonce := strings.TrimSpace(req.Header.Get("X-AW-Nonce"))
	bodyHash := strings.ToLower(strings.TrimSpace(req.Header.Get("X-AW-Body-SHA256")))
	sigStr := strings.TrimSpace(req.Header.Get("X-AW-Signature"))
	if devID == "" || tsStr == "" || nonce == "" || bodyHash == "" || sigStr == "" {
		return nil, "missing_auth_headers", "missing required X-AW-* authentication headers"
	}
	tsSec, err := strconv.ParseInt(tsStr, 10, 64)
	if err != nil {
		return nil, "invalid_timestamp", "invalid X-AW-Timestamp"
	}
	nowSec := now.Unix()
	if tsSec < nowSec-authWindowSec || tsSec > nowSec+authWindowSec {
		return nil, "timestamp_skew", "request timestamp outside ±60s window"
	}
	nonceBytes, err := base64.RawURLEncoding.DecodeString(nonce)
	if err != nil || len(nonceBytes) < 16 || len(nonce) > 128 {
		return nil, "invalid_nonce", "X-AW-Nonce must be base64url >= 16 random bytes"
	}
	actualSum := sha256.Sum256(rawBody)
	actualHex := hex.EncodeToString(actualSum[:])
	if subtle.ConstantTimeCompare([]byte(bodyHash), []byte(actualHex)) != 1 {
		return nil, "body_hash_mismatch", "X-AW-Body-SHA256 does not match body"
	}
	sigBytes, err := base64.RawURLEncoding.DecodeString(sigStr)
	if err != nil || len(sigBytes) == 0 {
		return nil, "invalid_signature", "malformed X-AW-Signature"
	}

	r.mu.Lock()
	dev, ok := r.devices[devID]
	if !ok {
		r.mu.Unlock()
		return nil, "unknown_device", "device not registered"
	}
	if dev.RevokedAtMs != nil {
		r.mu.Unlock()
		return nil, "device_revoked", "device has been revoked"
	}
	// Verify signature BEFORE consuming replay slot so forged requests cannot fill cache.
	msg := []byte(CanonicalSigningString(req.Method, CanonicalPathAndQuery(req.URL), tsStr, nonce, bodyHash))
	var sigOK bool
	switch dev.KeyAlg {
	case "ed25519":
		sigOK = len(sigBytes) == ed25519.SignatureSize && ed25519.Verify(dev.edPub, msg, sigBytes)
	case "ecdsa-p256":
		digest := sha256.Sum256(msg)
		sigOK = dev.ecdsaPub != nil && ecdsa.VerifyASN1(dev.ecdsaPub, digest[:], sigBytes)
	}
	if !sigOK {
		r.mu.Unlock()
		return nil, "invalid_signature", "request signature verification failed"
	}

	// Check & insert anti-replay nonce.
	bucket := r.replays[devID]
	if bucket == nil {
		bucket = make(map[string]int64)
		r.replays[devID] = bucket
	}
	// Opportunistic prune.
	if len(bucket) > 256 {
		for k, exp := range bucket {
			if exp <= nowSec {
				delete(bucket, k)
			}
		}
	}
	if exp, seen := bucket[nonce]; seen && exp > nowSec {
		r.mu.Unlock()
		return nil, "replay_detected", "replayed X-AW-Nonce rejected"
	}
	bucket[nonce] = nowSec + replayTTLSec
	dev.LastSeenAtMs = now.UnixMilli()
	cp := *dev
	r.mu.Unlock()
	return &cp, "", ""
}

// LocalAdminAuth manages the per-launch loopback-only admin token written to <dataDir>/admin.token.
// Used by THZH-Alice Cordis plugin #10 in Attach/Supervise mode; never valid over proxies.
type LocalAdminAuth struct {
	token string
	path  string
}

func InitLocalAdminAuth(dir string) (*LocalAdminAuth, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return nil, err
	}
	tok := base64.RawURLEncoding.EncodeToString(b)
	path := filepath.Join(dir, "admin.token")
	if err := writeFileAtomic(path, []byte(tok+"\n"), 0600); err != nil {
		return nil, err
	}
	return &LocalAdminAuth{token: tok, path: path}, nil
}

func (a *LocalAdminAuth) Close() {
	if a != nil && a.path != "" {
		_ = os.Remove(a.path)
	}
}

func (a *LocalAdminAuth) VerifyRequest(r *http.Request) bool {
	if a == nil || a.token == "" {
		return false
	}
	// Never trust forwarded/proxied requests for local admin.
	for _, hdr := range []string{"X-Forwarded-For", "X-Forwarded-Host", "Forwarded", "Tailscale-User-Login", "Tailscale-User-Name"} {
		if r.Header.Get(hdr) != "" {
			return false
		}
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	ip := net.ParseIP(host)
	if ip == nil || !ip.IsLoopback() {
		return false
	}
	got := strings.TrimSpace(r.Header.Get("X-AW-Local-Admin"))
	return got != "" && subtle.ConstantTimeCompare([]byte(got), []byte(a.token)) == 1
}

// Structured allowlist logger (P0-02): strictly emits ONLY allowlisted fields.
type safeLogEntry struct {
	TS             string `json:"ts"`
	Level          string `json:"level"`
	Event          string `json:"event"`
	ReqID          string `json:"reqId,omitempty"`
	DeviceID       string `json:"deviceId,omitempty"`
	MachineIDShort string `json:"machineIdShort,omitempty"`
	Method         string `json:"method,omitempty"`
	Path           string `json:"path,omitempty"`
	Status         int    `json:"status,omitempty"`
	LatencyMs      int64  `json:"latencyMs,omitempty"`
	ErrCode        string `json:"errCode,omitempty"`
}

var logOutMu sync.Mutex
var logOut io.Writer = io.Discard

func logSafe(entry safeLogEntry) {
	logOutMu.Lock()
	w := logOut
	logOutMu.Unlock()
	if w == nil || w == io.Discard {
		return
	}
	if entry.TS == "" {
		entry.TS = time.Now().UTC().Format("2006-01-02T15:04:05.000Z07:00")
	}
	if entry.Level == "" {
		entry.Level = "info"
	}
	b, err := json.Marshal(entry)
	if err != nil {
		return
	}
	logOutMu.Lock()
	_, _ = w.Write(append(b, '\n'))
	logOutMu.Unlock()
}
