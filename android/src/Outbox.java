package studio.prism.deck;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// Pre-POST persisted idempotent command & receipt state machine (P0-04, PROTOCOL_V2.md §7).
// Rules:
// 1. Persist placeholder BEFORE POST.
// 2. Same key + same digest -> idempotent; same key + different digest -> 409 idempotency_conflict.
// 3. Network drop / unknown response -> state='unknown' (amber warning), NEVER auto-retried, NEVER downgraded to draft.
// 4. Only GET /v2/receipts/{commandId} reconciles unknown state.
// 5. queued / approval_recorded / hook_claimed NEVER display as executed.
public final class Outbox {
    public static final class Entry {
        public final String commandId;
        public final String machineId;
        public final String deviceId;
        public final String agent;
        public final String sessionId;
        public final String action;
        public final String payloadSha256;
        public final String payloadJson;
        public final long createdAtMs;

        private Presence.ReceiptState state;
        private String evidenceType;
        private String turnId;
        private String sourceEventId;
        private String errorCode;
        private long updatedAtMs;

        public Entry(String commandId, String machineId, String deviceId, String agent, String sessionId,
                     String action, String payloadSha256, String payloadJson, long nowMs) {
            this.commandId = commandId;
            this.machineId = machineId;
            this.deviceId = deviceId;
            this.agent = agent;
            this.sessionId = sessionId;
            this.action = action;
            this.payloadSha256 = payloadSha256;
            this.payloadJson = payloadJson;
            this.createdAtMs = nowMs;
            this.updatedAtMs = nowMs;
            this.state = Presence.ReceiptState.PENDING_SEND;
            this.evidenceType = "none";
            this.turnId = "";
            this.sourceEventId = "";
            this.errorCode = "";
        }

        public Presence.ReceiptState state() { return state; }
        public String evidenceType() { return evidenceType; }
        public String turnId() { return turnId; }
        public String sourceEventId() { return sourceEventId; }
        public String errorCode() { return errorCode; }
        public long updatedAtMs() { return updatedAtMs; }

        public boolean isTerminal() {
            return state == Presence.ReceiptState.EXECUTED
                    || state == Presence.ReceiptState.REJECTED
                    || state == Presence.ReceiptState.FAILED;
        }

        // Strict P0-04 invariant: unknown state must NEVER auto-retry.
        public boolean canAutoRetry() {
            return false;
        }

        public boolean needsReceiptLookup() {
            return state == Presence.ReceiptState.UNKNOWN
                    || state == Presence.ReceiptState.COMMAND_SENT
                    || state == Presence.ReceiptState.ACCEPTED;
        }
    }

    public interface Store {
        void persistBeforePost(Entry e) throws IOException;
        void updateReceipt(Entry e);
    }

    public static final class VaultStore implements Store {
        private final MachineVault vault;
        public VaultStore(MachineVault vault) { this.vault = vault; }
        @Override public void persistBeforePost(Entry e) throws IOException {
            vault.insertOutboxBeforePost(new MachineVault.OutboxRow(
                    e.commandId, e.machineId, e.deviceId, e.agent, e.sessionId, e.action,
                    e.payloadSha256, e.payloadJson, e.state().wire, e.evidenceType(),
                    e.turnId(), e.sourceEventId(), e.errorCode(), e.createdAtMs, e.updatedAtMs()));
        }
        @Override public void updateReceipt(Entry e) {
            vault.updateOutboxReceipt(e.commandId, e.state().wire, e.evidenceType(),
                    e.turnId(), e.sourceEventId(), e.errorCode());
        }
    }

    private final Store store;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public Outbox(Store store) {
        this.store = store;
    }

    public synchronized Entry prepareBeforePost(String machineId, String deviceId, String agent,
                                                String sessionId, String action, String canonicalPayloadJson,
                                                String explicitCommandId) throws IOException {
        String cmdId = (explicitCommandId == null || explicitCommandId.isEmpty())
                ? "cmd_" + UUID.randomUUID().toString().replace("-", "")
                : explicitCommandId;
        String digest = PairUri.sha256Hex(canonicalPayloadJson.getBytes(StandardCharsets.UTF_8));
        Entry existing = entries.get(cmdId);
        if (existing != null) {
            if (!existing.payloadSha256.equals(digest)) {
                throw new IOException("idempotency_conflict: 同 commandId 参数摘要不一致");
            }
            return existing;
        }
        Entry e = new Entry(cmdId, machineId, deviceId, agent, sessionId, action, digest,
                canonicalPayloadJson, System.currentTimeMillis());
        if (store != null) store.persistBeforePost(e);
        entries.put(cmdId, e);
        return e;
    }

    public synchronized void markUnknownAfterTransportDrop(String commandId, String errCode) {
        Entry e = entries.get(commandId);
        if (e == null) return;
        e.state = Presence.ReceiptState.UNKNOWN;
        e.errorCode = errCode == null ? "transport_drop" : errCode;
        e.updatedAtMs = System.currentTimeMillis();
        if (store != null) store.updateReceipt(e);
    }

    public synchronized void markConflict(String commandId, String errCode) {
        Entry e = entries.get(commandId);
        if (e == null) return;
        e.state = Presence.ReceiptState.REJECTED;
        e.evidenceType = "rejected";
        e.errorCode = errCode == null ? "conflict" : errCode;
        e.updatedAtMs = System.currentTimeMillis();
        if (store != null) store.updateReceipt(e);
    }

    public synchronized void applyServerReceipt(String commandId, String rawState, String evidenceType,
                                                String turnId, String sourceEventId, String errCode) {
        Entry e = entries.get(commandId);
        if (e == null) return;
        e.state = Presence.effectiveReceiptState(rawState, evidenceType, turnId, sourceEventId);
        e.evidenceType = evidenceType == null ? "none" : evidenceType;
        e.turnId = turnId == null ? "" : turnId;
        e.sourceEventId = sourceEventId == null ? "" : sourceEventId;
        e.errorCode = errCode == null ? "" : errCode;
        e.updatedAtMs = System.currentTimeMillis();
        if (store != null) store.updateReceipt(e);
    }

    public synchronized Entry get(String commandId) { return entries.get(commandId); }

    public synchronized Map<String, Entry> all() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }

    public synchronized Entry latestForSession(String machineId, String agent, String sessionId) {
        Entry latest = null;
        for (Entry e : entries.values()) {
            if (e.machineId.equals(machineId) && e.agent.equals(agent) && e.sessionId.equals(sessionId)) {
                if (latest == null || e.createdAtMs >= latest.createdAtMs) latest = e;
            }
        }
        return latest;
    }

    public synchronized boolean hasUnknownForSession(String machineId, String agent, String sessionId) {
        for (Entry e : entries.values()) {
            if (e.machineId.equals(machineId) && e.agent.equals(agent) && e.sessionId.equals(sessionId)
                    && e.state() == Presence.ReceiptState.UNKNOWN) {
                return true;
            }
        }
        return false;
    }
}
