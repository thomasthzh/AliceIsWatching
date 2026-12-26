package studio.prism.deck;

import android.util.Log;

// Strict allowlist logger (PROTOCOL_V2.md §8, P0-02).
// Never logs private keys, signatures, QR URIs, nonces, prompt/diff bodies, or raw OS stack traces.
public final class SafeLog {
    private static final String TAG = "AliceWatchV2";

    private SafeLog() {}

    public static void event(String level, String eventName, String machineId, String deviceId,
                             String method, String path, int status, long latencyMs, String errCode) {
        String shortMid = machineId == null ? "-" : (machineId.length() > 8 ? machineId.substring(0, 8) : machineId);
        String safeDev = deviceId == null ? "-" : (deviceId.length() > 12 ? deviceId.substring(0, 12) : deviceId);
        String safePath = sanitizePath(path);
        String safeErr = errCode == null ? "" : errCode.replaceAll("[^A-Za-z0-9_.-]", "");
        String line = "ev=" + safeToken(eventName)
                + " mid=" + shortMid
                + " dev=" + safeDev
                + " m=" + safeToken(method)
                + " p=" + safePath
                + " st=" + status
                + " ms=" + latencyMs
                + (safeErr.isEmpty() ? "" : " err=" + safeErr);
        try {
            if ("ERROR".equals(level)) Log.e(TAG, line);
            else if ("WARN".equals(level)) Log.w(TAG, line);
            else Log.i(TAG, line);
        } catch (Throwable ignored) {
            // Pure-JVM unit tests stub android.util.Log
        }
    }

    private static String safeToken(String s) {
        if (s == null || s.isEmpty()) return "-";
        return s.replaceAll("[^A-Za-z0-9_.-]", "");
    }

    private static String sanitizePath(String path) {
        if (path == null || path.isEmpty()) return "-";
        int q = path.indexOf('?');
        String clean = q >= 0 ? path.substring(0, q) : path;
        if (clean.length() > 96) clean = clean.substring(0, 96);
        return clean;
    }
}
