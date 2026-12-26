package studio.prism.deck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Cross-machine merged Attention Inbox (MASTER_BLUEPRINT_V2 §3, P0-03, P0-04).
// Deduplicates strictly by 4-tuple (machineId, agent, sessionId, eventId).
// Deterministic sort: urgency ASC -> expiresAtMs ASC -> machineId ASC -> seq ASC.
public final class AttentionStore {
    public static final int URGENCY_APPROVAL_HIGH = 0;
    public static final int URGENCY_APPROVAL_NORMAL = 1;
    public static final int URGENCY_RECEIPT_UNKNOWN = 2;
    public static final int URGENCY_ERROR = 3;

    public static final class DedupKey {
        public final String machineId, agent, sessionId, eventId;
        public DedupKey(String machineId, String agent, String sessionId, String eventId) {
            this.machineId = machineId == null ? "" : machineId;
            this.agent = Presence.AgentKind.from(agent).wire;
            this.sessionId = sessionId == null ? "" : sessionId;
            this.eventId = eventId == null ? "" : eventId;
        }
        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DedupKey)) return false;
            DedupKey k = (DedupKey) o;
            return machineId.equals(k.machineId) && agent.equals(k.agent)
                    && sessionId.equals(k.sessionId) && eventId.equals(k.eventId);
        }
        @Override public int hashCode() {
            int h = machineId.hashCode();
            h = 31 * h + agent.hashCode();
            h = 31 * h + sessionId.hashCode();
            h = 31 * h + eventId.hashCode();
            return h;
        }
    }

    public static final class Item {
        public final DedupKey key;
        public final int urgency;
        public final String kind; // "approval" | "receipt_unknown" | "error"
        public final String title;
        public final String commandPreview;
        public final String cwd;
        public final String riskLevel; // low | medium | high
        public final String turnId;
        public final String contentVersion;
        public final long expiresAtMs;
        public final long serverRemainingAtReceiptMs;
        public final long receiptMonoMs;
        public final long seq;
        public final String status; // pending | approved | denied | expired | unknown

        public Item(DedupKey key, int urgency, String kind, String title, String commandPreview,
                    String cwd, String riskLevel, String turnId, String contentVersion,
                    long expiresAtMs, long serverRemainingAtReceiptMs, long receiptMonoMs,
                    long seq, String status) {
            this.key = key;
            this.urgency = urgency;
            this.kind = kind;
            this.title = title == null ? "" : title;
            this.commandPreview = commandPreview == null ? "" : commandPreview;
            this.cwd = cwd == null ? "" : cwd;
            this.riskLevel = riskLevel == null ? "medium" : riskLevel;
            this.turnId = turnId == null ? "" : turnId;
            this.contentVersion = contentVersion == null ? "" : contentVersion;
            this.expiresAtMs = expiresAtMs;
            this.serverRemainingAtReceiptMs = serverRemainingAtReceiptMs;
            this.receiptMonoMs = receiptMonoMs;
            this.seq = seq;
            this.status = status == null ? "pending" : status;
        }

        public boolean isHighRisk() { return "high".equalsIgnoreCase(riskLevel); }

        public long remainingMs(long nowMonoMs) {
            if (!"approval".equals(kind)) return Long.MAX_VALUE;
            return Signer.MonotonicClock.remainingMs(serverRemainingAtReceiptMs, receiptMonoMs, nowMonoMs);
        }

        public boolean isExpired(long nowMonoMs) {
            return "expired".equals(status) || ("approval".equals(kind) && remainingMs(nowMonoMs) <= 0L);
        }
    }

    private final Map<DedupKey, Item> items = new LinkedHashMap<>();

    public synchronized void upsert(Item item) {
        if (item == null) return;
        if ("approved".equals(item.status) || "denied".equals(item.status)) {
            items.remove(item.key);
            return;
        }
        items.put(item.key, item);
    }

    public synchronized void replaceForMachine(String machineId, List<Item> incoming) {
        List<DedupKey> drop = new ArrayList<>();
        for (DedupKey k : items.keySet()) {
            if (k.machineId.equals(machineId)) drop.add(k);
        }
        for (DedupKey k : drop) items.remove(k);
        if (incoming != null) {
            for (Item it : incoming) upsert(it);
        }
    }

    public synchronized void removeMachine(String machineId) {
        replaceForMachine(machineId, Collections.emptyList());
    }

    public synchronized int pendingCountForMachine(String machineId, long nowMonoMs) {
        int c = 0;
        for (Item it : items.values()) {
            if (it.key.machineId.equals(machineId) && !it.isExpired(nowMonoMs)) c++;
        }
        return c;
    }

    public synchronized List<Item> sortedActive(String machineFilter, long nowMonoMs) {
        List<Item> out = new ArrayList<>();
        for (Item it : items.values()) {
            if (machineFilter != null && !machineFilter.isEmpty() && !machineFilter.equals(it.key.machineId)) continue;
            if (it.isExpired(nowMonoMs)) continue;
            out.add(it);
        }
        Collections.sort(out, (a, b) -> {
            int c = Integer.compare(a.urgency, b.urgency);
            if (c != 0) return c;
            long expA = a.expiresAtMs <= 0 ? Long.MAX_VALUE : a.expiresAtMs;
            long expB = b.expiresAtMs <= 0 ? Long.MAX_VALUE : b.expiresAtMs;
            c = Long.compare(expA, expB);
            if (c != 0) return c;
            c = a.key.machineId.compareTo(b.key.machineId);
            if (c != 0) return c;
            return Long.compare(a.seq, b.seq);
        });
        return out;
    }
}
