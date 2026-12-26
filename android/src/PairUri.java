package studio.prism.deck;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

// Canonical Protocol v2.0 signed QR URI parser & offline Ed25519 verifier (P0-01).
// Format:
// alicewatch://pair?v=2&u=<https_url>&fp=<hex64>&pk=<b64url_32B>&n=<b64url_16B>&exp=<unix_s>&a=<alias>&os=<win|mac|lin>&sig=<b64url_64B>
public final class PairUri {
    public static final long MAX_TTL_SECONDS = 60L;
    public static final long CLOCK_SKEW_GRACE_SECONDS = 5L;

    public final String url;
    public final String machineId; // fp: 64 lowercase hex
    public final String pubKeyB64;
    public final byte[] pubKeyRaw;
    public final String nonce;
    public final long expSeconds;
    public final String alias;
    public final String os; // win | mac | lin
    public final String sigB64;

    private PairUri(String url, String machineId, String pubKeyB64, byte[] pubKeyRaw,
                    String nonce, long expSeconds, String alias, String os, String sigB64) {
        this.url = url;
        this.machineId = machineId;
        this.pubKeyB64 = pubKeyB64;
        this.pubKeyRaw = pubKeyRaw;
        this.nonce = nonce;
        this.expSeconds = expSeconds;
        this.alias = alias;
        this.os = os;
        this.sigB64 = sigB64;
    }

    public static PairUri parseAndVerify(String rawUri) throws IOException {
        return parseAndVerify(rawUri, System.currentTimeMillis() / 1000L, true);
    }

    public static PairUri parseAndVerify(String rawUri, long nowUnixSeconds, boolean requireTsNet) throws IOException {
        if (rawUri == null || rawUri.trim().isEmpty()) {
            throw new IOException("配对二维码内容为空");
        }
        String trimmed = rawUri.trim();
        if (trimmed.length() > 2048) {
            throw new IOException("配对链接过长");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (Exception e) {
            throw new IOException("配对链接格式无效");
        }
        if (!"alicewatch".equals(uri.getScheme()) || !"pair".equals(uri.getHost())) {
            throw new IOException("不是有效的 alicewatch://pair 配对码");
        }
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IOException("配对链接包含非法片段或用户信息");
        }
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            throw new IOException("配对链接缺少参数");
        }

        // Strict duplicate-parameter rejection (P0-01)
        Map<String, String> params = new HashMap<>();
        for (String pair : rawQuery.split("&", -1)) {
            int eq = pair.indexOf('=');
            if (eq <= 0) throw new IOException("配对参数格式错误");
            String k = decodeStrict(pair.substring(0, eq));
            String v = decodeStrict(pair.substring(eq + 1));
            if (params.containsKey(k)) {
                throw new IOException("配对链接包含重复参数：" + k);
            }
            params.put(k, v);
        }

        String v = req(params, "v");
        if (!"2".equals(v)) throw new IOException("不支持的配对协议版本：" + v);

        String url = canonicalHttpsUrl(req(params, "u"), requireTsNet);
        String fp = req(params, "fp");
        if (!fp.matches("^[0-9a-f]{64}$")) throw new IOException("主机指纹格式无效");

        String pkB64 = req(params, "pk");
        byte[] pkRaw;
        try {
            pkRaw = VaultCrypto.b64UrlDecode(pkB64);
        } catch (Exception e) {
            throw new IOException("主机公钥编码无效");
        }
        if (pkRaw.length != 32) throw new IOException("主机公钥长度无效");

        String computedFp = sha256Hex(pkRaw);
        if (!computedFp.equals(fp)) {
            throw new IOException("主机公钥与指纹不匹配");
        }

        String nonce = req(params, "n");
        byte[] nonceRaw;
        try {
            nonceRaw = VaultCrypto.b64UrlDecode(nonce);
        } catch (Exception e) {
            throw new IOException("配对一次性随机串无效");
        }
        if (nonceRaw.length < 16 || nonceRaw.length > 48) {
            throw new IOException("配对随机串长度无效");
        }

        long exp;
        try {
            exp = Long.parseLong(req(params, "exp"));
        } catch (NumberFormatException e) {
            throw new IOException("配对过期时间无效");
        }
        long remaining = exp - nowUnixSeconds;
        if (remaining <= 0) {
            throw new IOException("配对二维码已过期，请在电脑端重新生成");
        }
        if (remaining > MAX_TTL_SECONDS + CLOCK_SKEW_GRACE_SECONDS) {
            throw new IOException("配对二维码有效期超出 60 秒安全上限");
        }

        String alias = req(params, "a");
        if (alias.isEmpty() || alias.length() > 64) {
            throw new IOException("主机别名无效");
        }
        String os = req(params, "os");
        if (!"win".equals(os) && !"mac".equals(os) && !"lin".equals(os)) {
            throw new IOException("不支持的主机系统类型：" + os);
        }

        String sigB64 = req(params, "sig");
        byte[] sigRaw;
        try {
            sigRaw = VaultCrypto.b64UrlDecode(sigB64);
        } catch (Exception e) {
            throw new IOException("配对签名编码无效");
        }
        if (sigRaw.length != 64) throw new IOException("配对签名长度无效");

        byte[] signMsg = signingPayload(url, fp, nonce, exp, alias, os);
        if (!Ed25519Verify.verify(pkRaw, signMsg, sigRaw)) {
            throw new IOException("主机 Ed25519 签名校验失败，已拒绝配对");
        }

        return new PairUri(url, fp, pkB64, pkRaw, nonce, exp, alias, os, sigB64);
    }

    public static byte[] signingPayload(String url, String fp, String nonce, long expSeconds, String alias, String os) {
        String s = "alicewatch-pair-v2\n" + url + "\n" + fp + "\n" + nonce + "\n" + expSeconds + "\n" + alias + "\n" + os;
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public static String canonicalHttpsUrl(String raw, boolean requireTsNet) throws IOException {
        if (raw == null || raw.trim().isEmpty()) throw new IOException("缺少 HTTPS 网关地址");
        String s = raw.trim();
        URI u;
        try {
            u = new URI(s);
        } catch (Exception e) {
            throw new IOException("HTTPS 地址格式无效");
        }
        if (!"https".equalsIgnoreCase(u.getScheme())) {
            throw new IOException("仅允许 HTTPS 私网地址，拒绝明文连接");
        }
        if (u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null) {
            throw new IOException("网关地址不得包含用户信息、查询串或片段");
        }
        String path = u.getRawPath();
        if (path != null && !path.isEmpty() && !"/".equals(path)) {
            throw new IOException("网关地址不得附带子路径");
        }
        String host = u.getHost();
        if (host == null || host.isEmpty()) throw new IOException("缺少主机名");
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (requireTsNet && !lowerHost.endsWith(".ts.net")) {
            throw new IOException("仅接受 Tailscale Serve HTTPS 地址 (*.ts.net)");
        }
        int port = u.getPort();
        if (port == 443 || port < 0) {
            return "https://" + lowerHost;
        }
        return "https://" + lowerHost + ":" + port;
    }

    // Collision-safe short fingerprint display (starts at 8 chars, expands on collision).
    public static String shortFingerprint(String fp, Collection<String> allFingerprints) {
        if (fp == null || fp.length() < 8) return fp == null ? "" : fp;
        int len = 8;
        if (allFingerprints != null) {
            while (len < fp.length()) {
                String prefix = fp.substring(0, len);
                boolean collides = false;
                for (String other : allFingerprints) {
                    if (other != null && !other.equals(fp) && other.startsWith(prefix)) {
                        collides = true;
                        break;
                    }
                }
                if (!collides) break;
                len = Math.min(fp.length(), len + 4);
            }
        }
        return fp.substring(0, len);
    }

    public static String sha256Hex(byte[] raw) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String req(Map<String, String> m, String key) throws IOException {
        String val = m.get(key);
        if (val == null || val.isEmpty()) throw new IOException("配对链接缺少必填字段：" + key);
        return val;
    }

    private static String decodeStrict(String s) throws IOException {
        try {
            // Avoid turning literal '+' into space in query values like base64 if ever present;
            // standard URL encoding uses %20 or + for space in alias.
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            throw new IOException("配对参数 URL 解码失败");
        }
    }
}
