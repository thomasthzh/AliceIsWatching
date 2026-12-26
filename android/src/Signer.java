package studio.prism.deck;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Protocol v2.0 Request Signature & Anti-Replay Signer (PROTOCOL_V2.md §3).
// Uses per-machine hardware-backed AndroidKeyStore ECDSA P-256 keypair (zero raw Bearer tokens).
public final class Signer {
    public static final String EMPTY_BODY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    public static final String KEY_ALG_ECDSA_P256 = "ecdsa-p256";
    private static final SecureRandom RNG = new SecureRandom();

    public interface KeySigner {
        String keyAlg();
        String publicKeyB64Url() throws GeneralSecurityException;
        byte[] sign(byte[] payload) throws GeneralSecurityException;
    }

    public static final class SoftwareP256Signer implements KeySigner {
        private final KeyPair pair;
        public SoftwareP256Signer(KeyPair pair) { this.pair = pair; }
        public static SoftwareP256Signer generate() throws GeneralSecurityException {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
            gen.initialize(new ECGenParameterSpec("secp256r1"));
            return new SoftwareP256Signer(gen.generateKeyPair());
        }
        public String keyAlg() { return KEY_ALG_ECDSA_P256; }
        public String publicKeyB64Url() {
            return VaultCrypto.b64UrlEncode(pair.getPublic().getEncoded());
        }
        public PublicKey publicKey() { return pair.getPublic(); }
        public byte[] sign(byte[] payload) throws GeneralSecurityException {
            Signature sig = Signature.getInstance("SHA256withECDSA");
            sig.initSign(pair.getPrivate());
            sig.update(payload);
            return sig.sign();
        }
    }

    public static final class AndroidKeystoreP256Signer implements KeySigner {
        private final String alias;
        public AndroidKeystoreP256Signer(String machineId) {
            this.alias = signingAlias(machineId);
        }
        public static String signingAlias(String machineId) {
            return "alice.v2.sign." + machineId;
        }
        private KeyStore.PrivateKeyEntry ensureEntry() throws GeneralSecurityException, IOException {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (!ks.containsAlias(alias)) {
                KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
                kpg.initialize(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build());
                kpg.generateKeyPair();
            }
            return (KeyStore.PrivateKeyEntry) ks.getEntry(alias, null);
        }
        public String keyAlg() { return KEY_ALG_ECDSA_P256; }
        public String publicKeyB64Url() throws GeneralSecurityException {
            try {
                KeyStore.PrivateKeyEntry entry = ensureEntry();
                return VaultCrypto.b64UrlEncode(entry.getCertificate().getPublicKey().getEncoded());
            } catch (IOException e) {
                throw new GeneralSecurityException(e);
            }
        }
        public byte[] sign(byte[] payload) throws GeneralSecurityException {
            try {
                PrivateKey pk = ensureEntry().getPrivateKey();
                Signature sig = Signature.getInstance("SHA256withECDSA");
                sig.initSign(pk);
                sig.update(payload);
                return sig.sign();
            } catch (IOException e) {
                throw new GeneralSecurityException(e);
            }
        }
        public static void deleteKey(String machineId) {
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                String a = signingAlias(machineId);
                if (ks.containsAlias(a)) ks.deleteEntry(a);
            } catch (Exception ignored) {}
        }
    }

    // Server-calibrated monotonic clock: immune to +/-24h wall clock jumps (P0-04).
    public static final class MonotonicClock {
        private long serverOffsetMs = 0L;
        private boolean calibrated = false;
        private long baseMonoMs = 0L;
        private long baseServerMs = 0L;

        public synchronized void calibrate(long serverTimeMs, long elapsedRealtimeMs) {
            if (serverTimeMs <= 0) return;
            this.baseServerMs = serverTimeMs;
            this.baseMonoMs = elapsedRealtimeMs;
            this.serverOffsetMs = serverTimeMs - elapsedRealtimeMs;
            this.calibrated = true;
        }

        public synchronized long nowServerMs(long elapsedRealtimeMs, long fallbackWallMs) {
            if (!calibrated) return fallbackWallMs;
            return baseServerMs + Math.max(0L, elapsedRealtimeMs - baseMonoMs);
        }

        public synchronized long nowServerSeconds(long elapsedRealtimeMs, long fallbackWallMs) {
            return nowServerMs(elapsedRealtimeMs, fallbackWallMs) / 1000L;
        }

        // Remaining countdown anchored to elapsedRealtime when the approval was received.
        public static long remainingMs(long serverRemainingAtReceiptMs, long receiptMonoMs, long nowMonoMs) {
            long elapsed = Math.max(0L, nowMonoMs - receiptMonoMs);
            return Math.max(0L, serverRemainingAtReceiptMs - elapsed);
        }

        public static String formatCountdown(long remainingMs) {
            long sec = (remainingMs + 999L) / 1000L;
            if (sec <= 0) return "0:00";
            return String.format(Locale.ROOT, "%d:%02d", sec / 60L, sec % 60L);
        }
    }

    private Signer() {}

    // Canonical path + query sorted lexicographically by key (and value on tie), per PROTOCOL_V2.md §3.
    public static String canonicalPathAndQuery(String pathAndQuery) {
        if (pathAndQuery == null || pathAndQuery.isEmpty()) return "/";
        String p = pathAndQuery;
        int q = p.indexOf('?');
        String rawPath = q >= 0 ? p.substring(0, q) : p;
        if (!rawPath.startsWith("/")) rawPath = "/" + rawPath;
        if (q < 0 || q == p.length() - 1) return rawPath;

        String rawQuery = p.substring(q + 1);
        String[] parts = rawQuery.split("&");
        List<String[]> kvList = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            String v = eq >= 0 ? part.substring(eq + 1) : "";
            kvList.add(new String[]{k, v});
        }
        Collections.sort(kvList, (a, b) -> {
            int c = a[0].compareTo(b[0]);
            return c != 0 ? c : a[1].compareTo(b[1]);
        });
        if (kvList.isEmpty()) return rawPath;
        StringBuilder sb = new StringBuilder(rawPath).append('?');
        for (int i = 0; i < kvList.size(); i++) {
            if (i > 0) sb.append('&');
            sb.append(kvList.get(i)[0]).append('=').append(kvList.get(i)[1]);
        }
        return sb.toString();
    }

    public static String canonicalSigningString(String method, String pathAndQuery,
                                                long timestampSeconds, String nonce, String bodySha256) {
        return "alicewatch-req-v2\n"
                + method.toUpperCase(Locale.ROOT) + "\n"
                + canonicalPathAndQuery(pathAndQuery) + "\n"
                + timestampSeconds + "\n"
                + nonce + "\n"
                + bodySha256;
    }

    public static String generateNonce() {
        byte[] raw = new byte[18];
        RNG.nextBytes(raw);
        return VaultCrypto.b64UrlEncode(raw);
    }

    public static String sha256Body(byte[] body) {
        if (body == null || body.length == 0) return EMPTY_BODY_SHA256;
        return PairUri.sha256Hex(body);
    }

    public static Map<String, String> signRequest(KeySigner signer, String deviceId, String method,
                                                  String pathAndQuery, byte[] body, long timestampSeconds)
            throws GeneralSecurityException {
        return signRequest(signer, deviceId, method, pathAndQuery, body, timestampSeconds, generateNonce());
    }

    public static Map<String, String> signRequest(KeySigner signer, String deviceId, String method,
                                                  String pathAndQuery, byte[] body,
                                                  long timestampSeconds, String nonce)
            throws GeneralSecurityException {
        String bodyHash = sha256Body(body);
        String msg = canonicalSigningString(method, pathAndQuery, timestampSeconds, nonce, bodyHash);
        byte[] sig = signer.sign(msg.getBytes(StandardCharsets.UTF_8));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-AW-Device-Id", deviceId);
        headers.put("X-AW-Timestamp", String.valueOf(timestampSeconds));
        headers.put("X-AW-Nonce", nonce);
        headers.put("X-AW-Body-SHA256", bodyHash);
        headers.put("X-AW-Signature", VaultCrypto.b64UrlEncode(sig));
        return headers;
    }

    public static boolean verifyEcdsaP256(PublicKey pubKey, String method, String pathAndQuery,
                                          long timestampSeconds, String nonce, String bodySha256,
                                          String sigB64Url) {
        try {
            String msg = canonicalSigningString(method, pathAndQuery, timestampSeconds, nonce, bodySha256);
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(pubKey);
            verifier.update(msg.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(VaultCrypto.b64UrlDecode(sigB64Url));
        } catch (Exception e) {
            return false;
        }
    }

    public static String extractPathAndQuery(String fullUrl) {
        URI u = URI.create(fullUrl);
        String p = u.getRawPath();
        if (p == null || p.isEmpty()) p = "/";
        if (u.getRawQuery() != null && !u.getRawQuery().isEmpty()) {
            p += "?" + u.getRawQuery();
        }
        return p;
    }
}
