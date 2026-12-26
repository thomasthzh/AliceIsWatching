package studio.prism.deck;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

// Protocol v2.0 HTTPS transport client (ECDSA P-256 request signatures, zero long-lived raw Bearer tokens)
// + read-only legacy compatibility layer for existing Robolectric demo tests.
final class Link {
    static final int CONNECT_TIMEOUT_MS = 6000;
    static final int READ_TIMEOUT_MS = 18000;
    static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

    static final class Declined extends IOException {
        Declined(String msg) { super(msg); }
    }

    static final class ApiError extends IOException {
        final int status;
        final String code;
        final JSONObject body;
        ApiError(int status, String code, String message, JSONObject body) {
            super(message == null || message.isEmpty() ? ("网关返回 " + status) : message);
            this.status = status;
            this.code = code == null ? "" : code;
            this.body = body;
        }
        boolean isRevoked() { return status == 401 && "device_revoked".equals(code); }
        boolean isConflict() { return status == 409; }
    }

    private final SharedPreferences prefs;
    private final ConcurrentHashMap<String, Signer.MonotonicClock> clocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Signer.KeySigner> signers = new ConcurrentHashMap<>();

    // Legacy fields preserved for v1 demo/MobileTest compatibility (never used for v2 auth)
    String base = "", token = "", localId = "";
    volatile String etag = "";

    Link(Context app) {
        prefs = app.getSharedPreferences("prism", Context.MODE_PRIVATE);
        try {
            String host = prefs.getString("address", "");
            if (!host.isEmpty()) {
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, key(),
                        new GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)));
                c.updateAAD(host.getBytes(StandardCharsets.UTF_8));
                token = new String(c.doFinal(Base64.decode(prefs.getString("auth", ""), Base64.NO_WRAP)),
                        StandardCharsets.UTF_8);
                base = host;
                localId = prefs.getString("localId", Pocket.hash(token));
            }
        } catch (Exception ex) {
            base = token = "";
        }
    }

    Signer.MonotonicClock clockFor(String machineId) {
        Signer.MonotonicClock c = clocks.get(machineId);
        if (c == null) {
            c = new Signer.MonotonicClock();
            Signer.MonotonicClock prev = clocks.putIfAbsent(machineId, c);
            if (prev != null) c = prev;
        }
        return c;
    }

    Signer.KeySigner signerFor(String machineId) {
        Signer.KeySigner s = signers.get(machineId);
        if (s == null) {
            s = new Signer.AndroidKeystoreP256Signer(machineId);
            Signer.KeySigner prev = signers.putIfAbsent(machineId, s);
            if (prev != null) s = prev;
        }
        return s;
    }

    SecretKey key() throws Exception {
        KeyStore k = KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        if (k.containsAlias("prism_link")) return (SecretKey) k.getKey("prism_link", null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("prism_link",
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return g.generateKey();
    }

    String binding() { return base + "\n" + localId; }

    String nextId(String host, String value, boolean renew) throws IOException {
        if (!renew) return Pocket.hash(value);
        if (!host.equals(base) || base.isEmpty() || localId.isEmpty()) {
            throw new IOException("请在原电脑地址重新配对");
        }
        return localId;
    }

    void forget() {
        prefs.edit().clear().apply();
        etag = token = base = localId = "";
    }

    static String origin(String input) throws Exception {
        String s = input.trim();
        if (!s.contains("://")) s = "https://" + s;
        URI u = new URI(s);
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null
                || u.getRawQuery() != null || u.getRawFragment() != null
                || (!u.getPath().isEmpty() && !u.getPath().equals("/"))) {
            throw new IOException("请填写网关 HTTPS 地址，不带路径");
        }
        return "https://" + u.getRawAuthority();
    }

    // --- Protocol v2.0 Atomic Pairing Exchange (POST /v2/pair) ---
    JSONObject pairV2(PairUri pair) throws Exception {
        Signer.KeySigner signer = signerFor(pair.machineId);
        String deviceName = Build.MODEL != null && !Build.MODEL.isEmpty() ? Build.MODEL : "Android";
        if (deviceName.length() > 64) deviceName = deviceName.substring(0, 64);
        JSONObject req = new JSONObject();
        req.put("nonce", pair.nonce);
        req.put("deviceName", deviceName);
        req.put("platform", "android");
        req.put("keyAlg", signer.keyAlg());
        req.put("pubKey", signer.publicKeyB64Url());

        long t0 = SystemClock.elapsedRealtime();
        JSONObject resp = rawV2Request(pair.url, pair.machineId, null, "POST", "/v2/pair", req, false);
        long rtt = Math.max(0L, SystemClock.elapsedRealtime() - t0);
        if (!pair.machineId.equals(resp.optString("machineId"))) {
            throw new IOException("服务端返回的 machineId 与二维码指纹不一致");
        }
        long serverMs = resp.optLong("serverTimeMs", 0L);
        if (serverMs > 0) clockFor(pair.machineId).calibrate(serverMs, SystemClock.elapsedRealtime());
        SafeLog.event("INFO", "pair_v2_ok", pair.machineId, resp.optString("deviceId"), "POST", "/v2/pair", 200, rtt, "");
        return resp;
    }

    // --- Protocol v2.0 Authenticated Signed Endpoints ---
    JSONObject getHomeV2(MachineVault.MachineRecord m) throws Exception {
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", "/v2/home", null, true);
    }

    JSONObject getMachineV2(MachineVault.MachineRecord m) throws Exception {
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", "/v2/machine", null, true);
    }

    JSONObject getSessionSnapshotV2(MachineVault.MachineRecord m, String agent, String sessionId) throws Exception {
        String p = "/v2/sessions/" + URLEncoder.encode(agent, "UTF-8") + "/"
                + URLEncoder.encode(sessionId, "UTF-8") + "/snapshot";
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", p, null, true);
    }

    JSONObject getSessionHistoryV2(MachineVault.MachineRecord m, String agent, String sessionId,
                                   String beforeOffset, int limit) throws Exception {
        String p = "/v2/sessions/" + URLEncoder.encode(agent, "UTF-8") + "/"
                + URLEncoder.encode(sessionId, "UTF-8") + "/history?before="
                + URLEncoder.encode(beforeOffset, "UTF-8") + "&limit=" + limit;
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", p, null, true);
    }

    JSONObject postCommandV2(MachineVault.MachineRecord m, JSONObject commandBody) throws Exception {
        return rawV2Request(m.url, m.machineId, m.deviceId, "POST", "/v2/commands", commandBody, true);
    }

    JSONObject getReceiptV2(MachineVault.MachineRecord m, String commandId) throws Exception {
        String p = "/v2/receipts/" + URLEncoder.encode(commandId, "UTF-8");
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", p, null, true);
    }

    JSONObject decideApprovalV2(MachineVault.MachineRecord m, String approvalId, JSONObject body) throws Exception {
        String p = "/v2/approvals/" + URLEncoder.encode(approvalId, "UTF-8") + "/decide";
        return rawV2Request(m.url, m.machineId, m.deviceId, "POST", p, body, true);
    }

    JSONObject getArtifactV2(MachineVault.MachineRecord m, String artifactId) throws Exception {
        String p = "/v2/artifacts/" + URLEncoder.encode(artifactId, "UTF-8");
        return rawV2Request(m.url, m.machineId, m.deviceId, "GET", p, null, true);
    }

    private JSONObject rawV2Request(String baseUrl, String machineId, String deviceId,
                                    String method, String pathAndQuery, JSONObject body,
                                    boolean signed) throws Exception {
        String canonicalPath = Signer.canonicalPathAndQuery(pathAndQuery);
        byte[] bodyBytes = body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8);
        long t0 = SystemClock.elapsedRealtime();

        HttpsURLConnection h = (HttpsURLConnection) new URL(baseUrl + canonicalPath).openConnection();
        h.setRequestMethod(method);
        h.setConnectTimeout(CONNECT_TIMEOUT_MS);
        h.setReadTimeout(READ_TIMEOUT_MS);
        h.setInstanceFollowRedirects(false);
        h.setUseCaches(false);

        if (signed) {
            Signer.MonotonicClock clock = clockFor(machineId);
            long tsSec = clock.nowServerSeconds(SystemClock.elapsedRealtime(), System.currentTimeMillis());
            Map<String, String> headers = Signer.signRequest(
                    signerFor(machineId), deviceId, method, canonicalPath, bodyBytes, tsSec);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                h.setRequestProperty(e.getKey(), e.getValue());
            }
        }

        try {
            if (bodyBytes != null) {
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                h.setFixedLengthStreamingMode(bodyBytes.length);
                try (OutputStream os = h.getOutputStream()) {
                    os.write(bodyBytes);
                }
            }
            int status = h.getResponseCode();
            long latency = Math.max(0L, SystemClock.elapsedRealtime() - t0);
            String serverTimeHdr = h.getHeaderField("X-AW-Server-Time-Ms");
            if (serverTimeHdr != null && !serverTimeHdr.isEmpty()) {
                try {
                    clockFor(machineId).calibrate(Long.parseLong(serverTimeHdr.trim()), SystemClock.elapsedRealtime());
                } catch (NumberFormatException ignored) {}
            }
            if (status >= 300 && status < 400) {
                SafeLog.event("WARN", "http_redirect_blocked", machineId, deviceId, method, canonicalPath, status, latency, "redirect");
                throw new IOException("地址发生跳转，已拒绝（禁止非私网重定向）");
            }
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream in = (status >= 200 && status < 300) ? h.getInputStream() : h.getErrorStream()) {
                if (in != null) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        data.write(buf, 0, n);
                        if (data.size() > MAX_BODY_BYTES) throw new IOException("响应过大");
                    }
                }
            }
            String text = data.toString("UTF-8");
            JSONObject obj = text.isEmpty() ? new JSONObject() : new JSONObject(text);
            if (status < 200 || status >= 300) {
                String code = obj.optString("code", "http_" + status);
                String msg = obj.optString("message", obj.optString("error", "请求未完成 (" + status + ")"));
                SafeLog.event("WARN", "http_v2_err", machineId, deviceId, method, canonicalPath, status, latency, code);
                throw new ApiError(status, code, msg, obj);
            }
            SafeLog.event("INFO", "http_v2_ok", machineId, deviceId, method, canonicalPath, status, latency, "");
            return obj;
        } finally {
            h.disconnect();
        }
    }

    // Legacy read-only GET adapter for v1 demo/tests (never allows /v1/pair or silent write escalation)
    JSONObject fetch(String host, String auth, String path, JSONObject body, String tag) throws Exception {
        if ("pair".equals(path) || path.startsWith("pair?")) {
            throw new IOException("v1 配对已永久关闭，请使用 v2.0 签名二维码配对");
        }
        HttpsURLConnection h = (HttpsURLConnection) new URL(host + "/v1/" + path).openConnection();
        h.setConnectTimeout(CONNECT_TIMEOUT_MS);
        h.setReadTimeout(READ_TIMEOUT_MS);
        h.setInstanceFollowRedirects(false);
        h.setUseCaches(false);
        if (!auth.isEmpty()) h.setRequestProperty("Authorization", "Bearer " + auth);
        if (!tag.isEmpty()) h.setRequestProperty("If-None-Match", tag);
        try {
            if (body != null) {
                h.setRequestMethod("POST");
                h.setDoOutput(true);
                h.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                h.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = h.getOutputStream()) { os.write(bytes); }
            }
            int status = h.getResponseCode();
            if (status == 304) return null;
            if (status >= 300 && status < 400) throw new IOException("地址发生跳转，请检查私网地址");
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream in = status == 200 ? h.getInputStream() : h.getErrorStream()) {
                if (in == null) throw new IOException("网关返回 " + status);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    data.write(buf, 0, n);
                    if (data.size() > MAX_BODY_BYTES) throw new IOException("响应过大，请精简项目列表");
                }
            }
            JSONObject obj = new JSONObject(data.toString("UTF-8"));
            if (status == 409 && path.startsWith("follow?") && obj.has("error")) {
                throw new Declined(obj.optString("error"));
            }
            if (status != 200) throw new IOException(obj.optString("error", "连接未完成"));
            if (path.equals("home") || path.startsWith("home?")) obj.put("_tag", h.getHeaderField("ETag"));
            return obj;
        } finally {
            h.disconnect();
        }
    }
}
