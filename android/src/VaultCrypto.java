package studio.prism.deck;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

// Pure AES-256-GCM sealing/unsealing with explicit 96-bit IV, 128-bit auth tag,
// and AAD bound to schemaVersion + machineId (P0-03).
public final class VaultCrypto {
    public static final int SCHEMA_VERSION = 2;
    public static final int IV_BYTES = 12;
    public static final int TAG_BITS = 128;
    private static final SecureRandom RNG = new SecureRandom();

    private VaultCrypto() {}

    public static byte[] aad(int schemaVersion, String machineId, String purpose) {
        String id = machineId == null ? "" : machineId;
        String p = purpose == null ? "record" : purpose;
        return ("alice-vault-v" + schemaVersion + ":" + id + ":" + p).getBytes(StandardCharsets.UTF_8);
    }

    public static String seal(SecretKey key, String machineId, String purpose, String plaintext)
            throws GeneralSecurityException {
        return seal(key, SCHEMA_VERSION, machineId, purpose, plaintext, true);
    }

    // AndroidKeyStore AES-GCM forbids caller-supplied IV during ENCRYPT_MODE when randomizedEncryptionRequired=true;
    // software SecretKey accepts explicit SecureRandom IV or JCA default.
    public static String seal(SecretKey key, int schemaVersion, String machineId, String purpose,
                              String plaintext, boolean letProviderGenerateIv) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        if (letProviderGenerateIv) {
            c.init(Cipher.ENCRYPT_MODE, key);
        } else {
            byte[] iv = new byte[IV_BYTES];
            RNG.nextBytes(iv);
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        }
        c.updateAAD(aad(schemaVersion, machineId, purpose));
        byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] iv = c.getIV();
        if (iv == null || iv.length != IV_BYTES) {
            throw new GeneralSecurityException("Unexpected GCM IV length");
        }
        return b64UrlEncode(iv) + "." + b64UrlEncode(ct);
    }

    public static String unseal(SecretKey key, String machineId, String purpose, String sealed)
            throws GeneralSecurityException {
        return unseal(key, SCHEMA_VERSION, machineId, purpose, sealed);
    }

    public static String unseal(SecretKey key, int schemaVersion, String machineId, String purpose, String sealed)
            throws GeneralSecurityException {
        if (sealed == null) throw new GeneralSecurityException("Empty ciphertext");
        int dot = sealed.indexOf('.');
        if (dot <= 0 || dot >= sealed.length() - 1 || sealed.indexOf('.', dot + 1) >= 0) {
            throw new GeneralSecurityException("Malformed sealed blob");
        }
        byte[] iv = b64UrlDecode(sealed.substring(0, dot));
        byte[] ct = b64UrlDecode(sealed.substring(dot + 1));
        if (iv.length != IV_BYTES) throw new GeneralSecurityException("Invalid GCM IV length");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        c.updateAAD(aad(schemaVersion, machineId, purpose));
        byte[] pt = c.doFinal(ct);
        return new String(pt, StandardCharsets.UTF_8);
    }

    public static String b64UrlEncode(byte[] raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public static byte[] b64UrlDecode(String s) {
        return Base64.getUrlDecoder().decode(s);
    }
}
