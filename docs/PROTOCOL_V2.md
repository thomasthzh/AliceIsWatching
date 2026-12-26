# AliceIsWatching Protocol v2.0 Specification (`PROTOCOL_V2.md`)

> **Status**: LOCKED (Canonical wire contract paired with `protocol/v2/schema.json`)  
> **Single Gateway**: Go Host v2.0 on `127.0.0.1:47821`, exposed remotely solely via Tailscale Serve HTTPS (`*.ts.net`).  
> **Legacy Compatibility**: `/v1/pair` is **DISABLED (`410 Gone`)**; legacy `/v1/*` tokens are strictly **read-only fallback** on existing `/v1/*` GET routes and are rejected (`403 v1_readonly`) on `/v2/*` and any mutating endpoint.

---

## 1. Cryptographic Identities & Trust Root

### 1.1 Host Identity (`~/.alice-watching/identity.json`, mode `0600`)
- Persistent **Ed25519** keypair generated once on first initialization.
- `machineId`: `lowerHex(SHA-256(raw_32byte_ed25519_public_key))` (64 lowercase hex characters).
- **Fail-Closed Rule**: If `identity.json` exists and fails JSON parsing, key validation, or fingerprint check, the Host MUST exit non-zero and refuse to start. Silent regeneration is strictly forbidden.
- **Pinning Model**: Clients pin the application-layer `machineId` (Ed25519 public key fingerprint), NOT Tailscale Serve leaf TLS certificates (preventing mass re-pairing on automatic ACME cert renewal). If a previously paired HTTPS URL presents a different `machineId`, clients MUST halt and require explicit user re-trust without inheriting old approvals or drafts.

### 1.2 Device Registry (`~/.alice-watching/devices.json`, mode `0600`)
- Multi-device store keyed by opaque `deviceId` (UUIDv4/v7). Pairing Device B NEVER overwrites Device A.
- Each device stores:
  - `deviceId`, `deviceName`, `platform` (`android|ios|desktop|cli`)
  - `keyAlg`: `"ecdsa-p256"` (SPKI DER base64url; default for hardware-backed `AndroidKeyStore`) or `"ed25519"` (raw 32-byte base64url)
  - `pubKey`: base64url-encoded public key
  - `acl`: `{ "agents": ["codex","antigravity","dsh"], "sessionAllowlist": ["*"], "allowWrite": true, "allowApprove": true, "allowDeviceAdmin": false }`
  - `pairedAtMs`, `revokedAtMs` (nullable)
- **NO Long-Lived Bearer Tokens**: Neither Host nor Android stores or transmits static bearer tokens.

---

## 2. Signed QR Code Pairing (`alicewatch://pair`)

### 2.1 URI Format
```text
alicewatch://pair?v=2&u=<urlencoded_https_url>&fp=<machineId_hex64>&pk=<b64url_32B_ed25519_pub>&n=<b64url_16B_nonce>&exp=<unix_s>&a=<urlencoded_alias>&os=<win|mac|lin>&sig=<b64url_64B_ed25519_sig>
```
- `v`: `"2"` (required)
- `u`: Canonical `https://<host>.ts.net` base URL (no trailing slash, no query/fragment, HTTPS required for remote).
- `fp`: 64-char lowercase hex `machineId`.
- `pk`: Base64url (no padding) raw 32-byte Host Ed25519 public key (allows offline QR signature verification before any network call).
- `n`: Base64url 128-bit single-use random pairing nonce.
- `exp`: Unix timestamp in seconds; MUST satisfy `0 < exp - now <= 60`.
- `a`: Display alias (UTF-8, max 64 chars).
- `os`: `"win" | "mac" | "lin"`.
- `sig`: Base64url 64-byte Host Ed25519 signature over the exact UTF-8 string:
  ```text
  alicewatch-pair-v2\n<u>\n<fp>\n<n>\n<exp>\n<a>\n<os>
  ```
  where `u` and `a` are the URL-decoded canonical values.

### 2.2 QR Rendering Rules (Desktop & CLI)
- Error correction level **M**, pure black/white square modules, quiet zone `>= 4` modules on all sides.
- NO rounded modules, NO center logo overlay, NO animated scan lines.
- Physical module width `floor(W / (N + 8))`; if `< 4px`, display an enlarged modal view.

### 2.3 Atomic Pairing Exchange (`POST /v2/pair`)
- Unauthenticated endpoint guarded by Host/Origin check, 16 KiB body limit, and per-IP rate limit.
- **Request**:
  ```json
  {
    "nonce": "<b64url_16B>",
    "deviceName": "Pixel 9 Pro",
    "platform": "android",
    "keyAlg": "ecdsa-p256",
    "pubKey": "<b64url_spki_or_raw32>"
  }
  ```
- **Server Atomicity**: Under a single write lock, verify nonce exists, is unused, and `now <= exp`; atomically mark nonce consumed AND persist the new device entry (`fsync` + atomic rename of `devices.json`) in one transaction. Unredeemed nonces live strictly in memory and are discarded on Host restart.
- **Concurrency Guarantee**: 20 concurrent `POST /v2/pair` calls with the same nonce produce exactly 1 `200 OK` and 19 `409 nonce_used` / `410 nonce_expired`.
- **Response (`200 OK`)**:
  ```json
  {
    "machineId": "<hex64>",
    "machinePubKey": "<b64url_32B>",
    "alias": "thzh-270kp",
    "os": "win",
    "arch": "amd64",
    "deviceId": "dev_...",
    "acl": {"agents":["codex","antigravity","dsh"],"sessionAllowlist":["*"],"allowWrite":true,"allowApprove":true,"allowDeviceAdmin":false},
    "epoch": "1",
    "serverTimeMs": 1766700000000
  }
  ```

---

## 3. Request Signature & Anti-Replay Authentication

Every authenticated `/v2/*` request (including `GET /v2/stream`) MUST carry:

| Header | Format / Rule |
|---|---|
| `X-AW-Device-Id` | Registered `deviceId` (must not be revoked) |
| `X-AW-Timestamp` | Unix seconds (decimal integer); accepted within `±60s` of Host clock |
| `X-AW-Nonce` | Base64url `>= 16` random bytes; cached per `deviceId` for `>= 120s` (reused -> `401 replay_detected`) |
| `X-AW-Body-SHA256` | Lowercase hex SHA-256 of raw HTTP request body (`e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` for empty body) |
| `X-AW-Signature` | Base64url signature (`ecdsa-p256`: ASN.1 DER `SHA256withECDSA`; `ed25519`: raw 64B) |

**Canonical Signing String** (UTF-8, `\n` LF separated):
```text
alicewatch-req-v2\n<METHOD_UPPER>\n<CANONICAL_PATH_AND_QUERY>\n<X-AW-Timestamp>\n<X-AW-Nonce>\n<X-AW-Body-SHA256>
```
Where `<CANONICAL_PATH_AND_QUERY>` is the exact request path (`r.URL.EscapedPath()`), plus `?` + query parameters sorted lexicographically by key (and value on tie) when query parameters are non-empty.

Every response includes `X-AW-Server-Time-Ms` (decimal Unix ms) for client monotonic clock calibration.
On device revocation (`DELETE /v2/devices/{deviceId}`), Host immediately closes all active SSE streams belonging to that `deviceId` and returns `401 {"code":"device_revoked"}` on any subsequent call.

---

## 4. Endpoint Catalog

| Method & Path | Auth / ACL | Purpose |
|---|---|---|
| `GET /v2/health` | Public (minimal) | Liveness probe: `{"protocol":"v2","ok":true}` (zero secrets/hostnames) |
| `POST /v2/pair` | Nonce + Signature | Atomic 60s nonce redemption & device public key registration |
| `GET /v2/machine` | Device | Machine metadata, OS/arch, Tailscale Serve status (inspect-only), epoch, agent capabilities |
| `GET /v2/devices` | Device (`allowDeviceAdmin` or loopback IPC) | List paired & revoked devices (never exposes private material) |
| `DELETE /v2/devices/{deviceId}` | `allowDeviceAdmin` or loopback IPC | Revoke device immediately & sever its active SSE streams |
| `GET /v2/home` | Device | Atomic watermarked fleet/home snapshot (`scope:"summary"` watermark, sessions, pending approvals, recent receipts, agent states) |
| `GET /v2/sessions/{agent}/{sessionId}/snapshot` | Device (ACL) | Atomic watermarked focused session snapshot (`scope:"focus"` watermark, structured blocks, `historyTailOffset`, capabilities, active vs historical params) |
| `GET /v2/sessions/{agent}/{sessionId}/history` | Device (ACL) | Byte-offset reverse pagination `?before=<utf8ByteOffset>&limit=<n>` strictly over `[0, H)` frozen complete-LF watermark |
| `GET /v2/stream` | Device (ACL) | Scoped SSE stream (`?scope=summary\|focus&agent=...&sessionId=...`), supports `Last-Event-ID: <epoch>:<seq>:<scopeSeq>` |
| `POST /v2/commands` | Device (`allowWrite` + ACL) | Idempotent control dispatch (`send`, `steer`, `queue`, `interrupt`, `annotate`, `set_options`) |
| `GET /v2/receipts/{commandId}` | Device (same `deviceId` or admin) | Query authoritative persisted receipt state (`command-sent` -> `accepted` -> `executed\|rejected\|failed\|unknown`) |
| `POST /v2/approvals/{approvalId}/decide` | Device (`allowApprove` + ACL) | Atomic dual-phone approval arbitration bound to `(contentVersion, turnId, expiresAtMs)` |
| `GET /v2/artifacts/{artifactId}` | Device (ACL) | Serve server-mapped artifact file content + `version` hash (strict `lstat+realpath` containment, no raw paths) |
| `POST /v1/pair` | Disabled | Returns `410 Gone` (`v1_pair_disabled`) |
| `GET /v1/*` | Legacy read-only | Backward-compatible read-only adapter; mutating `/v1/*` rejected with `403 v1_readonly` |

---

## 5. Scoped SSE Streaming, Watermarks & Recovery

### 5.1 Event Envelope
Every SSE `data:` payload conforms to `protocol/v2/schema.json#/definitions/StreamEvent`:
```json
{
  "machineId": "<hex64>",
  "epoch": "4",
  "seq": "1029",
  "scope": "focus",
  "scopeSeq": "88",
  "agent": "codex",
  "sessionId": "0195a...",
  "type": "delta",
  "tsMs": 1766700001234,
  "payload": {
    "itemId": "msg_12",
    "attemptId": "att_1",
    "blockIndex": 0,
    "textDelta": "func main() {"
  }
}
```
SSE frame format:
```text
id: 4:1029:88
event: delta
data: {"machineId":"...","epoch":"4","seq":"1029","scope":"focus","scopeSeq":"88",...}

```
- **64-bit Integers**: `epoch`, `seq`, `scopeSeq`, and `before` byte offsets are serialized as **decimal strings** to avoid IEEE-754 precision loss.
- **Single-Writer Serialization**: One writer goroutine per Host assigns monotonic `seq`, updates ring buffer (`8192` slots / `16 MiB` dual cap), and fans out to subscribers.
- **Per-Frame Deadlines**: Global HTTP `WriteTimeout` (v1.2's 32s) MUST NOT apply to `/v2/stream`. Each write sets a rolling `5s` deadline (`http.ResponseController.SetWriteDeadline`); slow consumers whose bounded channel fills are closed cleanly so fast subscribers never drop frames.
- **Coalescing**: First `delta` of a burst flushes immediately; subsequent deltas coalesce up to `16ms` or `4 KiB` (whichever comes first). Any `approval`, `receipt`, or `state` event flushes pending text deltas first.
- **Heartbeats**:
  - `scope=focus`: `: keepalive <serverTimeMs>\n\n` every **2s**; client considers silent after **4s** and reconnects (meeting `<= 5s` focus recovery SLA).
  - `scope=summary`: `: keepalive <serverTimeMs>\n\n` every **15s** (summary fleet energy budget; NOT a 5s focus SLA).
- **Replay & Snapshot Handoff**:
  - Cursor is bound to `(machineId, scope, agent, sessionId, epoch)`.
  - On reconnect with `Last-Event-ID: <epoch>:<seq>:<scopeSeq>`, if `epoch` matches and `L-1 <= seq <= H` within the ring buffer, Host replays missed matching events; otherwise Host emits `event: snapshot_required` (`{"reason":"epoch_mismatch|ring_evicted|scope_changed"}`).
  - Client fetches `/v2/home` (for `summary`) or `/v2/sessions/{agent}/{sessionId}/snapshot` (for `focus`) and atomically commits state + cursor inside a single SQLite transaction.

---

## 6. Orthogonal Honest 7-State & Evidence Model

Host NEVER emits UI colors or icon names. State is expressed across three strictly independent axes:

1. **Transport Reachability (`transportState`)**: `discovered` | `offline` | `live-connected`
2. **Agent Control State (`agentState`) + Capability Bitmask (`capabilities`)**:
   - `agentState`: `discovered` | `history-only` | `hook-pending` | `live-connected`
   - `capabilities`: array subset of `["read", "send", "steer", "queue", "interrupt", "approve", "annotate", "set_options"]`. Unknown agents always have `agentState: "history-only"` and `capabilities: ["read"]`.
   - **Lease Decoupling**: Gateway SSE keepalive NEVER renews an agent adapter lease; if Codex `app-server`, DSH bridge, or AG hook disconnects, Host immediately revokes write/approve capabilities and emits a `state` event.
3. **Command Receipt State (`receipt.state` + `receipt.evidenceType`)**:
   - `command-sent` (`transport_ack` — persisted locally & queued to adapter)
   - `accepted` (`agent_accepted` | `turn_started` | `queued` | `hook_claimed` | `approval_recorded` — NEVER green `executed`!)
   - `executed` (`turn_completed` | `turn_interrupted` | `tool_exited` | `artifact_written` — MUST include correlating `turnId` and `sourceEventId`)
   - `rejected` | `failed` | `unknown` (post-dispatch ambiguity; NEVER auto-retried, NEVER downgraded to draft).

---

## 7. Idempotent Commands, Approvals & 3-Agent Specifics

### 7.1 `POST /v2/commands`
- Unique key: `(machineId, deviceId, commandId)`.
- Host persists placeholder receipt with `payloadSha256` BEFORE forwarding upstream.
- Duplicate `(machineId, deviceId, commandId)` with identical `payloadSha256`: returns `200 OK` with current persisted receipt.
- Duplicate `(machineId, deviceId, commandId)` with different `payloadSha256`: returns `409 {"code":"idempotency_conflict"}`.
- Supported `action` values:
  - `codex`: `send`, `interrupt`, `set_options` (explicit active vs historical params)
  - `dsh`: `send`, `steer` (next step), `queue` (next turn), `interrupt` (requires original `turnId` termination event before next send)
  - `antigravity`: `send` (via persistent atomic FIFO hook), `annotate` (bound to `{artifactId, version, byteRange: {start, end}, quote}`; version mismatch returns `409 {"code":"version_conflict"}` preserving client draft)

### 7.2 `POST /v2/approvals/{approvalId}/decide`
- Request: `{"commandId":"...","decision":"approve|deny","contentVersion":"...","turnId":"...","expiresAtMs":1766700060000}`.
- Host verifies `now <= expiresAtMs`, `contentVersion` & `turnId` match the live approval, and atomically claims the approval in persistent storage.
- Concurrent second phone receives `409 {"code":"already_decided","winnerDeviceId":"...","decision":"..."}`.
- Recording the decision sets receipt `evidenceType: "approval_recorded"` (`accepted`), NOT `executed`, until the upstream agent emits actual execution evidence.

---

## 8. Security & Logging Red Lines
- Bind strictly `127.0.0.1:47821`; reject non-loopback bind configs.
- Validate `Host` and `Origin` headers; reject Tailscale Funnel exposure.
- Never touch or modify `127.0.0.1:50100`.
- Structured log allowlist: `ts`, `level`, `event`, `reqId`, `deviceId`, `machineIdShort`, `method`, `path`, `status`, `latencyMs`, `errCode`. Forbidden in logs: private keys, signatures, QR URIs, nonces, prompt/diff bodies, raw OS/stack errors.
