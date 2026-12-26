package main

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os/exec"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"
)

// ServeStatus matches protocol/v2/schema.json#/$defs/ServeStatus.
type ServeStatus struct {
	TailscaleRunning bool   `json:"tailscaleRunning"`
	ServeActive      bool   `json:"serveActive"`
	FunnelActive     bool   `json:"funnelActive"`
	DNSName          string `json:"dnsName,omitempty"`
	HTTPSUrl         string `json:"httpsUrl,omitempty"`
	Reason           string `json:"reason,omitempty"`
}

// PairUriPayload matches protocol/v2/schema.json#/$defs/PairUriPayload.
type PairUriPayload struct {
	V   string `json:"v"`
	U   string `json:"u"`
	FP  string `json:"fp"`
	PK  string `json:"pk"`
	N   string `json:"n"`
	Exp int64  `json:"exp"`
	A   string `json:"a"`
	OS  string `json:"os"`
	Sig string `json:"sig"`
}

// PairRequest matches protocol/v2/schema.json#/$defs/PairRequest.
type PairRequest struct {
	Nonce      string `json:"nonce"`
	DeviceName string `json:"deviceName"`
	Platform   string `json:"platform"`
	KeyAlg     string `json:"keyAlg"`
	PubKey     string `json:"pubKey"`
}

// PairResponse matches protocol/v2/schema.json#/$defs/PairResponse.
type PairResponse struct {
	MachineID     string    `json:"machineId"`
	MachinePubKey string    `json:"machinePubKey"`
	Alias         string    `json:"alias"`
	OS            string    `json:"os"`
	Arch          string    `json:"arch"`
	DeviceID      string    `json:"deviceId"`
	ACL           DeviceACL `json:"acl"`
	Epoch         string    `json:"epoch"`
	ServerTimeMs  int64     `json:"serverTimeMs"`
}

// PairingBundle holds a newly minted signed pairing URI and its rendered QR forms.
type PairingBundle struct {
	URI         string         `json:"uri"`
	Payload     PairUriPayload `json:"payload"`
	Modules     int            `json:"modules"`
	SVG         string         `json:"svg"`
	TerminalQR  string         `json:"terminalQr"`
	ExpiresAtMs int64          `json:"expiresAtMs"`
}

type pairingNonce struct {
	exp  time.Time
	used bool
}

// PairingManager manages ephemeral 60s pairing nonces (strictly in memory) and
// atomic single-use redemption into DeviceRegistry.
type PairingManager struct {
	mu       sync.Mutex
	identity *HostIdentity
	devices  *DeviceRegistry
	nonces   map[string]*pairingNonce
	epochFn  func() string
}

func NewPairingManager(id *HostIdentity, reg *DeviceRegistry, epochFn func() string) *PairingManager {
	return &PairingManager{
		identity: id,
		devices:  reg,
		nonces:   map[string]*pairingNonce{},
		epochFn:  epochFn,
	}
}

func pairSigningString(u, fp, n string, exp int64, alias, osType string) string {
	return fmt.Sprintf("alicewatch-pair-v2\n%s\n%s\n%s\n%d\n%s\n%s", u, fp, n, exp, alias, osType)
}

// ValidateCanonicalBaseURL validates https://<host>[:port] with no trailing slash,
// no userinfo, no query, and no fragment.
func ValidateCanonicalBaseURL(raw string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil {
		return "", errors.New("invalid base URL")
	}
	if u.Scheme != "https" || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.ForceQuery {
		return "", errors.New("pairing URL must be canonical https:// without query, fragment, or userinfo")
	}
	if u.Path != "" && u.Path != "/" {
		return "", errors.New("pairing URL must not include a sub-path")
	}
	return "https://" + strings.ToLower(u.Host), nil
}

// CreatePairing mints a fresh 60s single-use signed alicewatch://pair URI + ECC-M QR.
func (pm *PairingManager) CreatePairing(baseURL string, ttl time.Duration) (PairingBundle, error) {
	if pm == nil || pm.identity == nil {
		return PairingBundle{}, errors.New("host identity unavailable")
	}
	canonURL, err := ValidateCanonicalBaseURL(baseURL)
	if err != nil {
		return PairingBundle{}, err
	}
	if ttl <= 0 || ttl > 60*time.Second {
		ttl = 60 * time.Second
	}
	nb := make([]byte, 16)
	if _, err := rand.Read(nb); err != nil {
		return PairingBundle{}, err
	}
	nonce := base64.RawURLEncoding.EncodeToString(nb)
	now := time.Now()
	expSec := now.Add(ttl).Unix()
	alias := brief(pm.identity.Alias, 64)
	if alias == "" {
		alias = "alice-host"
	}
	osType := currentOSType()

	signInput := pairSigningString(canonURL, pm.identity.MachineID, nonce, expSec, alias, osType)
	sig := ed25519.Sign(pm.identity.priv, []byte(signInput))
	sigB64 := base64.RawURLEncoding.EncodeToString(sig)

	pm.mu.Lock()
	// Prune expired nonces to stay bounded.
	for k, v := range pm.nonces {
		if now.After(v.exp.Add(5 * time.Minute)) {
			delete(pm.nonces, k)
		}
	}
	pm.nonces[nonce] = &pairingNonce{exp: time.Unix(expSec, 0)}
	pm.mu.Unlock()

	q := url.Values{}
	q.Set("v", "2")
	q.Set("u", canonURL)
	q.Set("fp", pm.identity.MachineID)
	q.Set("pk", pm.identity.PubKey)
	q.Set("n", nonce)
	q.Set("exp", strconv.FormatInt(expSec, 10))
	q.Set("a", alias)
	q.Set("os", osType)
	q.Set("sig", sigB64)
	uri := "alicewatch://pair?" + q.Encode()

	matrix, err := encodeQRM(uri)
	if err != nil {
		return PairingBundle{}, fmt.Errorf("encode QR: %w", err)
	}
	return PairingBundle{
		URI: uri,
		Payload: PairUriPayload{
			V:   "2",
			U:   canonURL,
			FP:  pm.identity.MachineID,
			PK:  pm.identity.PubKey,
			N:   nonce,
			Exp: expSec,
			A:   alias,
			OS:  osType,
			Sig: sigB64,
		},
		Modules:     len(matrix),
		SVG:         renderQRSVG(matrix, 4),
		TerminalQR:  renderQRTerminal(matrix, 4),
		ExpiresAtMs: expSec * 1000,
	}, nil
}

// VerifyPairURI performs the exact offline client-side verification specified in PROTOCOL_V2.md §2.1.
func VerifyPairURI(rawURI string, now time.Time) (PairUriPayload, error) {
	u, err := url.Parse(rawURI)
	if err != nil || u.Scheme != "alicewatch" || u.Host != "pair" {
		return PairUriPayload{}, errors.New("invalid alicewatch://pair URI")
	}
	q := u.Query()
	for _, k := range []string{"v", "u", "fp", "pk", "n", "exp", "a", "os", "sig"} {
		if len(q[k]) != 1 {
			return PairUriPayload{}, fmt.Errorf("missing or duplicate parameter %s", k)
		}
	}
	if q.Get("v") != "2" {
		return PairUriPayload{}, errors.New("unsupported pair URI version")
	}
	canonURL, err := ValidateCanonicalBaseURL(q.Get("u"))
	if err != nil || canonURL != q.Get("u") {
		return PairUriPayload{}, errors.New("non-canonical pairing URL")
	}
	expSec, err := strconv.ParseInt(q.Get("exp"), 10, 64)
	if err != nil || expSec <= now.Unix() || expSec-now.Unix() > 65 {
		return PairUriPayload{}, errors.New("pairing URI expired or TTL exceeds 60s")
	}
	pkBytes, err := base64.RawURLEncoding.DecodeString(q.Get("pk"))
	if err != nil || len(pkBytes) != ed25519.PublicKeySize {
		return PairUriPayload{}, errors.New("invalid Ed25519 public key")
	}
	sum := sha256.Sum256(pkBytes)
	if hex.EncodeToString(sum[:]) != q.Get("fp") {
		return PairUriPayload{}, errors.New("machine fingerprint mismatch")
	}
	sigBytes, err := base64.RawURLEncoding.DecodeString(q.Get("sig"))
	if err != nil || len(sigBytes) != ed25519.SignatureSize {
		return PairUriPayload{}, errors.New("invalid signature encoding")
	}
	signInput := pairSigningString(q.Get("u"), q.Get("fp"), q.Get("n"), expSec, q.Get("a"), q.Get("os"))
	if !ed25519.Verify(ed25519.PublicKey(pkBytes), []byte(signInput), sigBytes) {
		return PairUriPayload{}, errors.New("Ed25519 signature verification failed")
	}
	return PairUriPayload{
		V:   "2",
		U:   q.Get("u"),
		FP:  q.Get("fp"),
		PK:  q.Get("pk"),
		N:   q.Get("n"),
		Exp: expSec,
		A:   q.Get("a"),
		OS:  q.Get("os"),
		Sig: q.Get("sig"),
	}, nil
}

// Redeem atomically verifies & consumes a 60s nonce and persists the newly paired device
// under a single lock so 20 concurrent calls produce exactly 1 winner.
func (pm *PairingManager) Redeem(req PairRequest, now time.Time) (*PairResponse, int, string, string) {
	if pm == nil || pm.identity == nil || pm.devices == nil {
		return nil, 500, "internal_error", "pairing manager not initialized"
	}
	name := strings.TrimSpace(req.DeviceName)
	if name == "" || len(name) > 64 {
		return nil, 400, "invalid_request", "deviceName must be 1..64 characters"
	}
	switch req.Platform {
	case "android", "ios", "desktop", "cli":
	default:
		return nil, 400, "invalid_request", "invalid platform"
	}
	if _, _, err := parseDevicePubKey(req.KeyAlg, req.PubKey); err != nil {
		return nil, 400, "invalid_pubkey", err.Error()
	}

	pm.mu.Lock()
	defer pm.mu.Unlock()
	entry, ok := pm.nonces[req.Nonce]
	if !ok {
		return nil, 401, "invalid_nonce", "pairing nonce unknown or discarded on restart"
	}
	if entry.used {
		return nil, 409, "nonce_used", "pairing nonce already redeemed"
	}
	if now.After(entry.exp) {
		return nil, 410, "nonce_expired", "pairing nonce has expired"
	}
	// Mark consumed BEFORE writing devices.json; rollback if disk persist fails.
	entry.used = true
	dev, err := pm.devices.RegisterDevice(name, req.Platform, req.KeyAlg, req.PubKey, defaultDeviceACL())
	if err != nil {
		entry.used = false
		return nil, 500, "persist_failed", "failed to persist paired device"
	}
	epoch := "1"
	if pm.epochFn != nil {
		epoch = pm.epochFn()
	}
	return &PairResponse{
		MachineID:     pm.identity.MachineID,
		MachinePubKey: pm.identity.PubKey,
		Alias:         pm.identity.Alias,
		OS:            currentOSType(),
		Arch:          runtime.GOARCH,
		DeviceID:      dev.DeviceID,
		ACL:           dev.ACL,
		Epoch:         epoch,
		ServerTimeMs:  now.UnixMilli(),
	}, 200, "", ""
}

// InspectTailscale reads tailscale status --json and tailscale serve status --json
// strictly read-only (never mutates Serve config or enables Funnel).
func InspectTailscale(ctx context.Context) ServeStatus {
	tsPath, err := exec.LookPath("tailscale")
	if err != nil {
		return ServeStatus{Reason: "tailscale CLI not found in PATH"}
	}
	tctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	statusOut, err := exec.CommandContext(tctx, tsPath, "status", "--json").Output()
	if err != nil {
		return ServeStatus{Reason: "tailscale status unavailable"}
	}
	serveOut, _ := exec.CommandContext(tctx, tsPath, "serve", "status", "--json").Output()
	return ParseTailscaleStatus(statusOut, serveOut)
}

// ParseTailscaleStatus parses tailscale CLI v1.104+ JSON outputs (pure function for unit tests).
func ParseTailscaleStatus(statusJSON, serveJSON []byte) ServeStatus {
	var st struct {
		BackendState string   `json:"BackendState"`
		CertDomains  []string `json:"CertDomains"`
		Self         struct {
			DNSName string `json:"DNSName"`
			Online  bool   `json:"Online"`
		} `json:"Self"`
	}
	if json.Unmarshal(statusJSON, &st) != nil {
		return ServeStatus{Reason: "invalid tailscale status JSON"}
	}
	res := ServeStatus{
		TailscaleRunning: st.BackendState == "Running",
	}
	dns := ""
	if len(st.CertDomains) > 0 && strings.TrimSpace(st.CertDomains[0]) != "" {
		dns = strings.TrimSuffix(strings.TrimSpace(st.CertDomains[0]), ".")
	} else if st.Self.DNSName != "" {
		dns = strings.TrimSuffix(strings.TrimSpace(st.Self.DNSName), ".")
	}
	res.DNSName = dns
	if !res.TailscaleRunning {
		res.Reason = "tailscale backend state: " + st.BackendState
		return res
	}

	var serve struct {
		AllowFunnel map[string]bool `json:"AllowFunnel"`
		Web         map[string]struct {
			Handlers map[string]struct {
				Proxy string `json:"Proxy"`
			} `json:"Handlers"`
		} `json:"Web"`
	}
	if len(serveJSON) > 0 && json.Unmarshal(serveJSON, &serve) == nil {
		for _, enabled := range serve.AllowFunnel {
			if enabled {
				res.FunnelActive = true
			}
		}
		for hostPort, web := range serve.Web {
			for _, h := range web.Handlers {
				if strings.Contains(h.Proxy, "127.0.0.1:47821") || strings.Contains(h.Proxy, "localhost:47821") {
					res.ServeActive = true
					cleanHostPort := strings.TrimSuffix(hostPort, ":443")
					res.HTTPSUrl = "https://" + strings.ToLower(cleanHostPort)
					break
				}
			}
		}
	}
	if res.FunnelActive {
		res.Reason = "WARNING: Tailscale Funnel is active; AliceIsWatching must NEVER be exposed via public Funnel"
	} else if !res.ServeActive && dns != "" {
		res.HTTPSUrl = "https://" + strings.ToLower(dns) + ":8443"
		res.Reason = "Serve not yet configured; run explicitly: tailscale serve --bg --https=8443 http://127.0.0.1:47821"
	}
	return res
}

// =============================================================================
// Pure Go ISO/IEC 18004 QR Code Encoder (Byte Mode, Error Correction Level M)
// Supports Versions 1..20 (up to 666 bytes), pure black/white square modules.
// =============================================================================

type qrVersionM struct {
	ver          int
	totalCW      int
	ecPerBlock   int
	g1Blocks     int
	g1DataCW     int
	g2Blocks     int
	g2DataCW     int
	alignCenters []int
}

// ISO/IEC 18004 Table 9 (Error Correction Level M) for versions 1..20.
var qrTableM = []qrVersionM{
	{1, 26, 10, 1, 16, 0, 0, nil},
	{2, 44, 16, 1, 28, 0, 0, []int{6, 18}},
	{3, 70, 26, 1, 44, 0, 0, []int{6, 22}},
	{4, 100, 18, 2, 32, 0, 0, []int{6, 26}},
	{5, 134, 24, 2, 43, 0, 0, []int{6, 30}},
	{6, 172, 16, 4, 27, 0, 0, []int{6, 34}},
	{7, 196, 18, 4, 31, 0, 0, []int{6, 22, 38}},
	{8, 242, 22, 2, 38, 2, 39, []int{6, 24, 42}},
	{9, 292, 22, 3, 36, 2, 37, []int{6, 26, 46}},
	{10, 346, 26, 4, 43, 1, 44, []int{6, 28, 50}},
	{11, 404, 30, 1, 50, 4, 51, []int{6, 30, 54}},
	{12, 466, 22, 6, 36, 2, 37, []int{6, 32, 58}},
	{13, 532, 22, 8, 37, 1, 38, []int{6, 34, 62}},
	{14, 581, 24, 4, 40, 5, 41, []int{6, 26, 46, 66}},
	{15, 655, 24, 5, 41, 5, 42, []int{6, 26, 48, 70}},
	{16, 733, 28, 7, 45, 3, 46, []int{6, 26, 50, 74}},
	{17, 815, 28, 10, 46, 1, 47, []int{6, 30, 54, 78}},
	{18, 901, 26, 9, 43, 4, 44, []int{6, 30, 56, 82}},
	{19, 991, 26, 3, 44, 11, 45, []int{6, 30, 58, 86}},
	{20, 1085, 26, 3, 41, 13, 42, []int{6, 34, 62, 90}},
}

var gfExp [512]byte
var gfLog [256]byte

func init() {
	x := 1
	for i := 0; i < 255; i++ {
		gfExp[i] = byte(x)
		gfLog[x] = byte(i)
		x <<= 1
		if x&0x100 != 0 {
			x ^= 0x11d
		}
	}
	for i := 255; i < 512; i++ {
		gfExp[i] = gfExp[i-255]
	}
}

func gfMul(a, b byte) byte {
	if a == 0 || b == 0 {
		return 0
	}
	return gfExp[int(gfLog[a])+int(gfLog[b])]
}

func rsGeneratorPoly(degree int) []byte {
	poly := []byte{1}
	for i := 0; i < degree; i++ {
		next := make([]byte, len(poly)+1)
		factor := gfExp[i]
		for j, p := range poly {
			next[j] ^= p
			next[j+1] ^= gfMul(p, factor)
		}
		poly = next
	}
	return poly
}

func rsRemainder(data []byte, ecLen int) []byte {
	gen := rsGeneratorPoly(ecLen)
	res := make([]byte, ecLen)
	for _, b := range data {
		factor := b ^ res[0]
		copy(res, res[1:])
		res[ecLen-1] = 0
		for i := 0; i < ecLen; i++ {
			res[i] ^= gfMul(gen[i+1], factor)
		}
	}
	return res
}

type bitBuf struct {
	bytes []byte
	nbits int
}

func (b *bitBuf) appendBits(val uint32, length int) {
	for i := length - 1; i >= 0; i-- {
		bit := (val >> i) & 1
		if b.nbits%8 == 0 {
			b.bytes = append(b.bytes, 0)
		}
		if bit != 0 {
			b.bytes[len(b.bytes)-1] |= 1 << (7 - (b.nbits % 8))
		}
		b.nbits++
	}
}

func encodeQRM(text string) ([][]bool, error) {
	raw := []byte(text)
	var chosen *qrVersionM
	for i := range qrTableM {
		v := &qrTableM[i]
		dataCW := v.g1Blocks*v.g1DataCW + v.g2Blocks*v.g2DataCW
		ccBits := 8
		if v.ver >= 10 {
			ccBits = 16
		}
		neededBits := 4 + ccBits + len(raw)*8
		if neededBits <= dataCW*8 {
			chosen = v
			break
		}
	}
	if chosen == nil {
		return nil, errors.New("payload too large for QR Level M (v1..20)")
	}
	dataCW := chosen.g1Blocks*chosen.g1DataCW + chosen.g2Blocks*chosen.g2DataCW
	var bb bitBuf
	bb.appendBits(0b0100, 4) // Byte mode
	if chosen.ver < 10 {
		bb.appendBits(uint32(len(raw)), 8)
	} else {
		bb.appendBits(uint32(len(raw)), 16)
	}
	for _, b := range raw {
		bb.appendBits(uint32(b), 8)
	}
	// Terminator
	rem := dataCW*8 - bb.nbits
	if rem > 4 {
		rem = 4
	}
	bb.appendBits(0, rem)
	for bb.nbits%8 != 0 {
		bb.appendBits(0, 1)
	}
	pad := []byte{0xEC, 0x11}
	for i := 0; len(bb.bytes) < dataCW; i++ {
		bb.bytes = append(bb.bytes, pad[i%2])
	}

	// Split into blocks & compute RS ECC.
	totalBlocks := chosen.g1Blocks + chosen.g2Blocks
	dataBlocks := make([][]byte, totalBlocks)
	ecBlocks := make([][]byte, totalBlocks)
	off := 0
	for i := 0; i < totalBlocks; i++ {
		blen := chosen.g1DataCW
		if i >= chosen.g1Blocks {
			blen = chosen.g2DataCW
		}
		blk := bb.bytes[off : off+blen]
		off += blen
		dataBlocks[i] = blk
		ecBlocks[i] = rsRemainder(blk, chosen.ecPerBlock)
	}

	// Interleave data codewords, then EC codewords.
	maxDataLen := chosen.g1DataCW
	if chosen.g2DataCW > maxDataLen {
		maxDataLen = chosen.g2DataCW
	}
	codewords := make([]byte, 0, chosen.totalCW)
	for c := 0; c < maxDataLen; c++ {
		for b := 0; b < totalBlocks; b++ {
			if c < len(dataBlocks[b]) {
				codewords = append(codewords, dataBlocks[b][c])
			}
		}
	}
	for c := 0; c < chosen.ecPerBlock; c++ {
		for b := 0; b < totalBlocks; b++ {
			codewords = append(codewords, ecBlocks[b][c])
		}
	}

	size := chosen.ver*4 + 17
	modules := make([][]bool, size)
	isFunc := make([][]bool, size)
	for y := 0; y < size; y++ {
		modules[y] = make([]bool, size)
		isFunc[y] = make([]bool, size)
	}
	setFunc := func(x, y int, dark bool) {
		if x >= 0 && x < size && y >= 0 && y < size {
			modules[y][x] = dark
			isFunc[y][x] = true
		}
	}

	// Timing patterns
	for i := 0; i < size; i++ {
		setFunc(6, i, i%2 == 0)
		setFunc(i, 6, i%2 == 0)
	}
	// Finder patterns + separators
	drawFinder := func(cx, cy int) {
		for dy := -4; dy <= 4; dy++ {
			for dx := -4; dx <= 4; dx++ {
				dist := max(absInt(dx), absInt(dy))
				dark := dist != 2 && dist != 4
				setFunc(cx+dx, cy+dy, dark)
			}
		}
	}
	drawFinder(3, 3)
	drawFinder(size-4, 3)
	drawFinder(3, size-4)

	// Alignment patterns
	for _, cy := range chosen.alignCenters {
		for _, cx := range chosen.alignCenters {
			if (cx == 6 && cy == 6) || (cx == 6 && cy == size-7) || (cx == size-7 && cy == 6) {
				continue
			}
			for dy := -2; dy <= 2; dy++ {
				for dx := -2; dx <= 2; dx++ {
					dist := max(absInt(dx), absInt(dy))
					setFunc(cx+dx, cy+dy, dist != 1)
				}
			}
		}
	}

	// Reserve format info & dark module
	drawFormat := func(mask int) {
		// Level M = 00 -> 2-bit format indicator 00, combined with 3-bit mask.
		data := (0b00 << 3) | mask
		remBits := data
		for i := 0; i < 10; i++ {
			remBits = (remBits << 1) ^ ((remBits >> 9) * 0x537)
		}
		bits := ((data << 10) | remBits) ^ 0x5412
		for i := 0; i <= 5; i++ {
			setFunc(8, i, ((bits>>i)&1) != 0)
		}
		setFunc(8, 7, ((bits>>6)&1) != 0)
		setFunc(8, 8, ((bits>>7)&1) != 0)
		setFunc(7, 8, ((bits>>8)&1) != 0)
		for i := 9; i < 15; i++ {
			setFunc(14-i, 8, ((bits>>i)&1) != 0)
		}
		for i := 0; i < 8; i++ {
			setFunc(size-1-i, 8, ((bits>>i)&1) != 0)
		}
		for i := 8; i < 15; i++ {
			setFunc(8, size-15+i, ((bits>>i)&1) != 0)
		}
		setFunc(8, size-8, true)
	}
	drawFormat(0)

	// Version info for v >= 7
	if chosen.ver >= 7 {
		remBits := chosen.ver
		for i := 0; i < 12; i++ {
			remBits = (remBits << 1) ^ ((remBits >> 11) * 0x1F25)
		}
		bits := (chosen.ver << 12) | remBits
		for i := 0; i < 18; i++ {
			bit := ((bits >> i) & 1) != 0
			a := size - 11 + i%3
			b := i / 3
			setFunc(a, b, bit)
			setFunc(b, a, bit)
		}
	}

	// Place codeword bits in zigzag columns.
	bitIdx := 0
	totalBits := len(codewords) * 8
	for right := size - 1; right >= 1; right -= 2 {
		if right == 6 {
			right = 5
		}
		upward := ((right + 1) & 2) == 0
		for vert := 0; vert < size; vert++ {
			y := vert
			if upward {
				y = size - 1 - vert
			}
			for j := 0; j < 2; j++ {
				x := right - j
				if !isFunc[y][x] {
					dark := false
					if bitIdx < totalBits {
						dark = ((codewords[bitIdx>>3] >> (7 - (bitIdx & 7))) & 1) != 0
						bitIdx++
					}
					modules[y][x] = dark
				}
			}
		}
	}

	// Select optimal mask (0..7) minimizing penalty score.
	bestMask := 0
	bestPenalty := int(^uint(0) >> 1)
	for mask := 0; mask < 8; mask++ {
		applyMask(modules, isFunc, mask)
		drawFormat(mask)
		p := qrPenalty(modules)
		if p < bestPenalty {
			bestPenalty = p
			bestMask = mask
		}
		applyMask(modules, isFunc, mask) // XOR undo
	}
	applyMask(modules, isFunc, bestMask)
	drawFormat(bestMask)
	return modules, nil
}

func absInt(x int) int {
	if x < 0 {
		return -x
	}
	return x
}

func applyMask(modules, isFunc [][]bool, mask int) {
	size := len(modules)
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			if isFunc[y][x] {
				continue
			}
			var inv bool
			switch mask {
			case 0:
				inv = (x+y)%2 == 0
			case 1:
				inv = y%2 == 0
			case 2:
				inv = x%3 == 0
			case 3:
				inv = (x+y)%3 == 0
			case 4:
				inv = (x/3+y/2)%2 == 0
			case 5:
				inv = (x*y)%2+(x*y)%3 == 0
			case 6:
				inv = ((x*y)%2+(x*y)%3)%2 == 0
			case 7:
				inv = ((x+y)%2+(x*y)%3)%2 == 0
			}
			if inv {
				modules[y][x] = !modules[y][x]
			}
		}
	}
}

func qrPenalty(m [][]bool) int {
	n := len(m)
	score := 0
	// Rule 1: adjacent same-color runs >= 5
	for y := 0; y < n; y++ {
		runColor := m[y][0]
		runLen := 1
		for x := 1; x < n; x++ {
			if m[y][x] == runColor {
				runLen++
			} else {
				if runLen >= 5 {
					score += 3 + (runLen - 5)
				}
				runColor = m[y][x]
				runLen = 1
			}
		}
		if runLen >= 5 {
			score += 3 + (runLen - 5)
		}
	}
	for x := 0; x < n; x++ {
		runColor := m[0][x]
		runLen := 1
		for y := 1; y < n; y++ {
			if m[y][x] == runColor {
				runLen++
			} else {
				if runLen >= 5 {
					score += 3 + (runLen - 5)
				}
				runColor = m[y][x]
				runLen = 1
			}
		}
		if runLen >= 5 {
			score += 3 + (runLen - 5)
		}
	}
	// Rule 2: 2x2 blocks
	for y := 0; y < n-1; y++ {
		for x := 0; x < n-1; x++ {
			c := m[y][x]
			if c == m[y][x+1] && c == m[y+1][x] && c == m[y+1][x+1] {
				score += 3
			}
		}
	}
	// Rule 4: dark ratio balance
	dark := 0
	for y := 0; y < n; y++ {
		for x := 0; x < n; x++ {
			if m[y][x] {
				dark++
			}
		}
	}
	total := n * n
	k := absInt(dark*20-total*10) / total
	score += k * 10
	return score
}

// renderQRSVG produces a strict black/white square-module SVG with quietZone >= 4
// and zero rounded corners or overlays (PROTOCOL_V2.md §2.2).
func renderQRSVG(modules [][]bool, quietZone int) string {
	if quietZone < 4 {
		quietZone = 4
	}
	n := len(modules)
	dim := n + 2*quietZone
	var sb strings.Builder
	fmt.Fprintf(&sb, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" shape-rendering="crispEdges"><rect width="%d" height="%d" fill="#FFFFFF"/><path fill="#000000" d="`, dim, dim, dim, dim)
	for y := 0; y < n; y++ {
		for x := 0; x < n; x++ {
			if modules[y][x] {
				fmt.Fprintf(&sb, "M%d %dh1v1h-1z", x+quietZone, y+quietZone)
			}
		}
	}
	sb.WriteString(`"/></svg>`)
	return sb.String()
}

// renderQRTerminal renders a compact Unicode half-block terminal QR with >=4-module quiet zone.
func renderQRTerminal(modules [][]bool, quietZone int) string {
	if quietZone < 4 {
		quietZone = 4
	}
	n := len(modules)
	dim := n + 2*quietZone
	at := func(x, y int) bool {
		mx := x - quietZone
		my := y - quietZone
		if mx < 0 || my < 0 || mx >= n || my >= n {
			return false // white quiet zone
		}
		return modules[my][mx]
	}
	var sb strings.Builder
	for y := 0; y < dim; y += 2 {
		for x := 0; x < dim; x++ {
			// On dark terminals, render light background with full/half blocks so camera sees dark modules on white.
			topDark := at(x, y)
			botDark := y+1 < dim && at(x, y+1)
			switch {
			case !topDark && !botDark:
				sb.WriteRune('█')
			case !topDark && botDark:
				sb.WriteRune('▀')
			case topDark && !botDark:
				sb.WriteRune('▄')
			default:
				sb.WriteRune(' ')
			}
		}
		sb.WriteByte('\n')
	}
	return sb.String()
}
