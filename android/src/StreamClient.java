package studio.prism.deck;

import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.HttpsURLConnection;

// Scoped SSE Client (P0-05, PROTOCOL_V2.md §5):
// - Maintains N summary streams (15s keepalive / 35s silence watchdog) + 1 focused stream (2s keepalive / 4s silence watchdog).
// - Dedicated control pool lives separately in Main/Link so commands never queue behind SSE.
// - Sends Last-Event-ID: <epoch>:<seq>:<scopeSeq> on reconnect.
// - Aborts old sockets immediately on network change or screen-off (<= 5s stop SLA).
// - Stops retrying immediately on 401 device_revoked and freezes ONLY that machineId.
public final class StreamClient {
    public static final int FOCUS_READ_TIMEOUT_MS = 4000;
    public static final int SUMMARY_READ_TIMEOUT_MS = 35000;
    public static final int CONNECT_TIMEOUT_MS = 5000;

    public static final class SseFrame {
        public final String id;
        public final String event;
        public final String data;
        public final boolean isKeepalive;
        public final long keepaliveServerMs;

        public SseFrame(String id, String event, String data, boolean isKeepalive, long keepaliveServerMs) {
            this.id = id == null ? "" : id;
            this.event = event == null ? "message" : event;
            this.data = data == null ? "" : data;
            this.isKeepalive = isKeepalive;
            this.keepaliveServerMs = keepaliveServerMs;
        }
    }

    // Pure-Java incremental SSE line parser (unit-testable on JVM).
    public static final class SseLineParser {
        private String id = "";
        private String event = "message";
        private final StringBuilder data = new StringBuilder();
        private boolean hasData = false;

        public SseFrame feedLine(String line) {
            if (line == null) return null;
            if (line.isEmpty()) {
                if (!hasData) {
                    resetEvent();
                    return null;
                }
                SseFrame out = new SseFrame(id, event, data.toString(), false, 0L);
                resetEvent();
                return out;
            }
            if (line.startsWith(":")) {
                String comment = line.substring(1).trim();
                if (comment.startsWith("keepalive")) {
                    long ts = 0L;
                    String rest = comment.substring("keepalive".length()).trim();
                    if (!rest.isEmpty()) {
                        try { ts = Long.parseLong(rest); } catch (NumberFormatException ignored) {}
                    }
                    return new SseFrame("", "keepalive", "", true, ts);
                }
                return null;
            }
            int colon = line.indexOf(':');
            String field = colon >= 0 ? line.substring(0, colon) : line;
            String val = colon >= 0 ? line.substring(colon + 1) : "";
            if (val.startsWith(" ")) val = val.substring(1);
            switch (field) {
                case "id":
                    id = val;
                    break;
                case "event":
                    event = val.isEmpty() ? "message" : val;
                    break;
                case "data":
                    if (hasData) data.append('\n');
                    data.append(val);
                    hasData = true;
                    break;
                default:
                    break;
            }
            return null;
        }

        private void resetEvent() {
            event = "message";
            data.setLength(0);
            hasData = false;
        }
    }

    public static final class ParsedCursor {
        public final String epoch;
        public final String seq;
        public final String scopeSeq;
        public ParsedCursor(String epoch, String seq, String scopeSeq) {
            this.epoch = epoch; this.seq = seq; this.scopeSeq = scopeSeq;
        }
        public static ParsedCursor parse(String lastEventId) {
            if (lastEventId == null || lastEventId.isEmpty()) return null;
            String[] parts = lastEventId.split(":", -1);
            if (parts.length < 2) return null;
            return new ParsedCursor(parts[0], parts[1], parts.length >= 3 ? parts[2] : "0");
        }
    }

    public interface Callback {
        void onConnected(String machineId, String scope, long rttMs);
        void onKeepalive(String machineId, String scope, long serverTimeMs);
        void onEvent(String machineId, String scope, String agent, String sessionId, SseFrame frame);
        void onRevoked(String machineId);
        void onDisconnected(String machineId, String scope, String errCode);
        String getLastEventId(String machineId, String scope, String agent, String sessionId);
        Signer.MonotonicClock getClock(String machineId);
        Signer.KeySigner getSigner(String machineId);
    }

    private final class StreamWorker implements Runnable {
        final String key;
        final MachineVault.MachineRecord machine;
        final String scope;
        final String agent;
        final String sessionId;
        final AtomicBoolean stopped = new AtomicBoolean(false);
        volatile HttpsURLConnection activeConn;

        StreamWorker(String key, MachineVault.MachineRecord machine, String scope, String agent, String sessionId) {
            this.key = key;
            this.machine = machine;
            this.scope = scope;
            this.agent = agent == null ? "" : agent;
            this.sessionId = sessionId == null ? "" : sessionId;
        }

        void abort() {
            stopped.set(true);
            HttpsURLConnection c = activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
        }

        @Override
        public void run() {
            int attempt = 0;
            while (!stopped.get() && !paused.get()) {
                int gen = networkGeneration.get();
                HttpsURLConnection conn = null;
                try {
                    StringBuilder path = new StringBuilder("/v2/stream?scope=").append(scope);
                    if ("focus".equals(scope)) {
                        path.append("&agent=").append(URLEncoder.encode(agent, "UTF-8"));
                        path.append("&sessionId=").append(URLEncoder.encode(sessionId, "UTF-8"));
                    }
                    String pathAndQuery = Signer.canonicalPathAndQuery(path.toString());
                    String fullUrl = machine.url + pathAndQuery;
                    Signer.MonotonicClock clock = callback.getClock(machine.machineId);
                    long tsSec = clock != null
                            ? clock.nowServerSeconds(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                            : System.currentTimeMillis() / 1000L;
                    Map<String, String> authHeaders = Signer.signRequest(
                            callback.getSigner(machine.machineId),
                            machine.deviceId, "GET", pathAndQuery, null, tsSec);

                    long t0 = SystemClock.elapsedRealtime();
                    conn = (HttpsURLConnection) new URL(fullUrl).openConnection();
                    activeConn = conn;
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                    conn.setReadTimeout("focus".equals(scope) ? FOCUS_READ_TIMEOUT_MS : SUMMARY_READ_TIMEOUT_MS);
                    conn.setInstanceFollowRedirects(false);
                    conn.setUseCaches(false);
                    conn.setRequestProperty("Accept", "text/event-stream");
                    conn.setRequestProperty("Cache-Control", "no-cache");
                    for (Map.Entry<String, String> h : authHeaders.entrySet()) {
                        conn.setRequestProperty(h.getKey(), h.getValue());
                    }
                    String lastId = callback.getLastEventId(machine.machineId, scope, agent, sessionId);
                    if (lastId != null && !lastId.isEmpty()) {
                        conn.setRequestProperty("Last-Event-ID", lastId);
                    }

                    int status = conn.getResponseCode();
                    long rttMs = Math.max(0L, SystemClock.elapsedRealtime() - t0);
                    String serverTsHdr = conn.getHeaderField("X-AW-Server-Time-Ms");
                    if (serverTsHdr != null && clock != null) {
                        try {
                            clock.calibrate(Long.parseLong(serverTsHdr.trim()), SystemClock.elapsedRealtime());
                        } catch (NumberFormatException ignored) {}
                    }

                    if (status == 401) {
                        SafeLog.event("WARN", "sse_revoked", machine.machineId, machine.deviceId, "GET", "/v2/stream", 401, rttMs, "device_revoked");
                        stopped.set(true);
                        callback.onRevoked(machine.machineId);
                        return;
                    }
                    if (status != 200) {
                        throw new IOException("http_" + status);
                    }

                    attempt = 0;
                    callback.onConnected(machine.machineId, scope, rttMs);
                    SafeLog.event("INFO", "sse_connected", machine.machineId, machine.deviceId, "GET", "/v2/stream", 200, rttMs, "");

                    SseLineParser parser = new SseLineParser();
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8), 8192)) {
                        String line;
                        while (!stopped.get() && !paused.get() && networkGeneration.get() == gen
                                && (line = br.readLine()) != null) {
                            SseFrame frame = parser.feedLine(line);
                            if (frame == null) continue;
                            if (frame.isKeepalive) {
                                if (frame.keepaliveServerMs > 0 && clock != null) {
                                    clock.calibrate(frame.keepaliveServerMs, SystemClock.elapsedRealtime());
                                }
                                callback.onKeepalive(machine.machineId, scope, frame.keepaliveServerMs);
                            } else {
                                callback.onEvent(machine.machineId, scope, agent, sessionId, frame);
                            }
                        }
                    }
                } catch (Exception e) {
                    if (!stopped.get() && !paused.get()) {
                        callback.onDisconnected(machine.machineId, scope, "stream_drop");
                    }
                } finally {
                    activeConn = null;
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                }

                if (stopped.get() || paused.get()) break;
                // Immediate reconnect on network generation change; bounded backoff otherwise (focus <= 2s)
                if (networkGeneration.get() != gen) {
                    attempt = 0;
                    continue;
                }
                long maxBackoff = "focus".equals(scope) ? 1500L : 8000L;
                long delayMs = Math.min(maxBackoff, 250L << Math.min(attempt++, 5));
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private final Callback callback;
    private final ExecutorService streamPool = Executors.newCachedThreadPool();
    private final ConcurrentHashMap<String, StreamWorker> summaryWorkers = new ConcurrentHashMap<>();
    private volatile StreamWorker focusWorker;
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicInteger networkGeneration = new AtomicInteger(0);

    public StreamClient(Callback callback) {
        this.callback = callback;
    }

    public synchronized void startSummary(MachineVault.MachineRecord m) {
        if (m == null || !m.isActive()) return;
        stopSummary(m.machineId);
        if (paused.get()) return;
        StreamWorker w = new StreamWorker("sum:" + m.machineId, m, "summary", "", "");
        summaryWorkers.put(m.machineId, w);
        streamPool.execute(w);
    }

    public synchronized void stopSummary(String machineId) {
        StreamWorker old = summaryWorkers.remove(machineId);
        if (old != null) old.abort();
    }

    public synchronized void startFocus(MachineVault.MachineRecord m, String agent, String sessionId) {
        stopFocus();
        if (m == null || !m.isActive() || paused.get()) return;
        StreamWorker w = new StreamWorker("foc:" + m.machineId + ":" + agent + ":" + sessionId,
                m, "focus", agent, sessionId);
        focusWorker = w;
        streamPool.execute(w);
    }

    public synchronized void stopFocus() {
        StreamWorker old = focusWorker;
        focusWorker = null;
        if (old != null) old.abort();
    }

    // Called immediately on Android ConnectivityManager network change (P0-05):
    // Aborts stale sockets so streams rebuild immediately over new Tailscale/Wi-Fi/5G path.
    public synchronized void onNetworkChanged() {
        networkGeneration.incrementAndGet();
        for (StreamWorker w : summaryWorkers.values()) {
            HttpsURLConnection c = w.activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
        }
        StreamWorker fw = focusWorker;
        if (fw != null && fw.activeConn != null) {
            try { fw.activeConn.disconnect(); } catch (Exception ignored) {}
        }
    }

    // Screen-off / background stop (MASTER_BLUEPRINT_V2 §5: stop streams within <= 5s, 0 background wakeups).
    public synchronized void pauseAll() {
        paused.set(true);
        for (StreamWorker w : summaryWorkers.values()) w.abort();
        summaryWorkers.clear();
        stopFocus();
    }

    public synchronized void resumeAll() {
        paused.set(false);
    }

    public synchronized void shutdown() {
        pauseAll();
        streamPool.shutdownNow();
    }
}
