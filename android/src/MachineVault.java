package studio.prism.deck;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

// Multi-machine SQLite + per-machine Android Keystore AES-256-GCM & ECDSA P-256 trust store (P0-03).
// Eliminates v1.2 single-slot SharedPreferences; enforces optimistic `rev` lock, re-entrant migration,
// per-machine revocation isolation, and fingerprint-change re-trust freeze.
public final class MachineVault extends SQLiteOpenHelper {
    public static final String DB_NAME = "alice_watching_v2.db";
    public static final int DB_VERSION = 2;
    public static final int MAX_OUTBOX_PER_MACHINE = 128;

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_REVOKED = "revoked";
    public static final String STATUS_RETRUST = "retrust_required";

    public static final class MachineRecord {
        public final String machineId;
        public final String url;
        public final String pubKeyB64;
        public final String alias;
        public final String os;
        public final String arch;
        public final String deviceId;
        public final String aclJson;
        public final String epoch;
        public final String status;
        public final long rev;
        public final long pairedAtMs;
        public final long lastSeenMs;
        public final long rttMs;
        public final String pendingNewFingerprint;

        public MachineRecord(String machineId, String url, String pubKeyB64, String alias, String os, String arch,
                             String deviceId, String aclJson, String epoch, String status, long rev,
                             long pairedAtMs, long lastSeenMs, long rttMs, String pendingNewFingerprint) {
            this.machineId = machineId;
            this.url = url;
            this.pubKeyB64 = pubKeyB64;
            this.alias = alias;
            this.os = os;
            this.arch = arch;
            this.deviceId = deviceId;
            this.aclJson = aclJson;
            this.epoch = epoch;
            this.status = status;
            this.rev = rev;
            this.pairedAtMs = pairedAtMs;
            this.lastSeenMs = lastSeenMs;
            this.rttMs = rttMs;
            this.pendingNewFingerprint = pendingNewFingerprint == null ? "" : pendingNewFingerprint;
        }

        public boolean isActive() { return STATUS_ACTIVE.equals(status); }
        public boolean isRevoked() { return STATUS_REVOKED.equals(status); }
        public boolean needsRetrust() { return STATUS_RETRUST.equals(status); }
    }

    public static final class CursorRecord {
        public final String machineId, scope, agent, sessionId, epoch, seq, scopeSeq;
        public CursorRecord(String machineId, String scope, String agent, String sessionId,
                            String epoch, String seq, String scopeSeq) {
            this.machineId = machineId;
            this.scope = scope;
            this.agent = agent;
            this.sessionId = sessionId;
            this.epoch = epoch;
            this.seq = seq;
            this.scopeSeq = scopeSeq;
        }
        public String lastEventId() {
            if (epoch == null || epoch.isEmpty() || seq == null || seq.isEmpty()) return "";
            return epoch + ":" + seq + ":" + (scopeSeq == null || scopeSeq.isEmpty() ? "0" : scopeSeq);
        }
    }

    public static final class DraftRecord {
        public final String text;
        public final int scrollPos;
        public final int scrollTop;
        public DraftRecord(String text, int scrollPos, int scrollTop) {
            this.text = text == null ? "" : text;
            this.scrollPos = scrollPos;
            this.scrollTop = scrollTop;
        }
    }

    public static final class OutboxRow {
        public final String commandId, machineId, deviceId, agent, sessionId, action, payloadSha256;
        public final String payloadJson, state, evidenceType, turnId, sourceEventId, errorCode;
        public final long createdAtMs, updatedAtMs;
        public OutboxRow(String commandId, String machineId, String deviceId, String agent, String sessionId,
                         String action, String payloadSha256, String payloadJson, String state,
                         String evidenceType, String turnId, String sourceEventId, String errorCode,
                         long createdAtMs, long updatedAtMs) {
            this.commandId = commandId; this.machineId = machineId; this.deviceId = deviceId;
            this.agent = agent; this.sessionId = sessionId; this.action = action;
            this.payloadSha256 = payloadSha256; this.payloadJson = payloadJson; this.state = state;
            this.evidenceType = evidenceType; this.turnId = turnId; this.sourceEventId = sourceEventId;
            this.errorCode = errorCode; this.createdAtMs = createdAtMs; this.updatedAtMs = updatedAtMs;
        }
    }

    public interface KeyProvider {
        SecretKey getOrCreateAesKey(String machineId) throws GeneralSecurityException;
        void deleteMachineKeys(String machineId);
    }

    public static final class AndroidKeystoreProvider implements KeyProvider {
        public static String aesAlias(String machineId) { return "alice.v2." + machineId; }
        public SecretKey getOrCreateAesKey(String machineId) throws GeneralSecurityException {
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                String alias = aesAlias(machineId);
                if (ks.containsAlias(alias)) {
                    return (SecretKey) ks.getKey(alias, null);
                }
                KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                gen.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build());
                return gen.generateKey();
            } catch (IOException e) {
                throw new GeneralSecurityException(e);
            }
        }
        public void deleteMachineKeys(String machineId) {
            try {
                KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
                ks.load(null);
                String alias = aesAlias(machineId);
                if (ks.containsAlias(alias)) ks.deleteEntry(alias);
            } catch (Exception ignored) {}
            Signer.AndroidKeystoreP256Signer.deleteKey(machineId);
        }
    }

    private final Context appContext;
    private final KeyProvider keyProvider;

    public MachineVault(Context ctx) {
        this(ctx.getApplicationContext(), new AndroidKeystoreProvider());
    }

    public MachineVault(Context ctx, KeyProvider keyProvider) {
        super(ctx, DB_NAME, null, DB_VERSION);
        this.appContext = ctx;
        this.keyProvider = keyProvider;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS machines ("
                + "machine_id TEXT PRIMARY KEY,"
                + "url TEXT NOT NULL,"
                + "pubkey_b64 TEXT NOT NULL,"
                + "alias TEXT NOT NULL,"
                + "os TEXT NOT NULL,"
                + "arch TEXT,"
                + "device_id TEXT NOT NULL,"
                + "acl_json TEXT,"
                + "epoch TEXT DEFAULT '0',"
                + "status TEXT NOT NULL DEFAULT 'active',"
                + "rev INTEGER NOT NULL DEFAULT 1,"
                + "paired_at_ms INTEGER NOT NULL DEFAULT 0,"
                + "last_seen_ms INTEGER NOT NULL DEFAULT 0,"
                + "rtt_ms INTEGER NOT NULL DEFAULT -1,"
                + "pending_new_fp TEXT DEFAULT ''"
                + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_machines_url ON machines(url)");

        db.execSQL("CREATE TABLE IF NOT EXISTS cursors ("
                + "machine_id TEXT NOT NULL,"
                + "scope TEXT NOT NULL,"
                + "agent TEXT NOT NULL,"
                + "session_id TEXT NOT NULL,"
                + "epoch TEXT NOT NULL,"
                + "seq TEXT NOT NULL,"
                + "scope_seq TEXT NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL,"
                + "PRIMARY KEY(machine_id, scope, agent, session_id)"
                + ")");

        db.execSQL("CREATE TABLE IF NOT EXISTS outbox ("
                + "command_id TEXT PRIMARY KEY,"
                + "machine_id TEXT NOT NULL,"
                + "device_id TEXT NOT NULL,"
                + "agent TEXT NOT NULL,"
                + "session_id TEXT NOT NULL,"
                + "action TEXT NOT NULL,"
                + "payload_sha256 TEXT NOT NULL,"
                + "sealed_payload TEXT,"
                + "state TEXT NOT NULL,"
                + "evidence_type TEXT DEFAULT 'none',"
                + "turn_id TEXT DEFAULT '',"
                + "source_event_id TEXT DEFAULT '',"
                + "error_code TEXT DEFAULT '',"
                + "created_at_ms INTEGER NOT NULL,"
                + "updated_at_ms INTEGER NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_outbox_machine ON outbox(machine_id, agent, session_id)");

        db.execSQL("CREATE TABLE IF NOT EXISTS drafts ("
                + "machine_id TEXT NOT NULL,"
                + "agent TEXT NOT NULL,"
                + "session_id TEXT NOT NULL,"
                + "sealed_text TEXT,"
                + "scroll_pos INTEGER NOT NULL DEFAULT 0,"
                + "scroll_top INTEGER NOT NULL DEFAULT 0,"
                + "updated_at_ms INTEGER NOT NULL,"
                + "PRIMARY KEY(machine_id, agent, session_id)"
                + ")");

        db.execSQL("CREATE TABLE IF NOT EXISTS meta ("
                + "k TEXT PRIMARY KEY,"
                + "v TEXT NOT NULL"
                + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    // Re-entrant v1.2 SharedPreferences("prism") migration:
    // Records legacy host URL for user notice only (v1 bearer tokens are NOT promoted to v2 auth),
    // commits into SQLite meta + verifies readback BEFORE clearing old v1 prefs (P0-01, P0-03).
    public synchronized boolean migrateLegacyV1IfNeeded() {
        SQLiteDatabase db = getWritableDatabase();
        String done = getMeta(db, "v1_migrated");
        if ("1".equals(done)) return false;
        SharedPreferences legacy = appContext.getSharedPreferences("prism", Context.MODE_PRIVATE);
        String oldHost = legacy.getString("address", "");
        db.beginTransaction();
        try {
            if (!oldHost.isEmpty()) {
                putMeta(db, "legacy_v1_host", oldHost);
            }
            putMeta(db, "v1_migrated", "1");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        // Verify committed readback before clearing legacy v1 token material
        if ("1".equals(getMeta(db, "v1_migrated")) && !oldHost.isEmpty()) {
            legacy.edit().remove("auth").remove("iv").remove("address").apply();
            SafeLog.event("INFO", "v1_migrated", "", "", "LOCAL", "/vault/migrate", 200, 0, "");
            return true;
        }
        return false;
    }

    public synchronized String getLegacyMigratedHost() {
        return getMeta(getReadableDatabase(), "legacy_v1_host");
    }

    // Upsert a paired machine. Checks if the same URL already belongs to a DIFFERENT machineId
    // (fingerprint change requires explicit re-trust and must NEVER overwrite old drafts/approvals silently).
    public synchronized MachineRecord upsertPairedMachine(String machineId, String url, String pubKeyB64,
                                                          String alias, String os, String arch,
                                                          String deviceId, String aclJson, String epoch,
                                                          boolean explicitRetrust) throws IOException {
        SQLiteDatabase db = getWritableDatabase();
        MachineRecord conflictByUrl = findByUrlLocked(db, url);
        if (conflictByUrl != null && !conflictByUrl.machineId.equals(machineId)) {
            if (!explicitRetrust) {
                markRetrustRequiredLocked(db, conflictByUrl.machineId, machineId);
                throw new IOException("该地址的主机指纹已变化（" + PairUri.shortFingerprint(machineId, null)
                        + "），需人工重新确认信任，已冻结旧连接");
            }
            // User explicitly confirmed re-trust: freeze/remove stale URL binding on old record
            ContentValues oldCv = new ContentValues();
            oldCv.put("status", STATUS_REVOKED);
            oldCv.put("pending_new_fp", "");
            oldCv.put("rev", conflictByUrl.rev + 1);
            db.update("machines", oldCv, "machine_id=? AND rev=?",
                    new String[]{conflictByUrl.machineId, String.valueOf(conflictByUrl.rev)});
        }

        long now = System.currentTimeMillis();
        MachineRecord existing = getMachineLocked(db, machineId);
        long nextRev = existing == null ? 1L : existing.rev + 1L;
        ContentValues cv = new ContentValues();
        cv.put("machine_id", machineId);
        cv.put("url", url);
        cv.put("pubkey_b64", pubKeyB64);
        cv.put("alias", alias);
        cv.put("os", os);
        cv.put("arch", arch == null ? "" : arch);
        cv.put("device_id", deviceId);
        cv.put("acl_json", aclJson == null ? "{}" : aclJson);
        cv.put("epoch", epoch == null ? "0" : epoch);
        cv.put("status", STATUS_ACTIVE);
        cv.put("rev", nextRev);
        cv.put("paired_at_ms", existing == null ? now : existing.pairedAtMs);
        cv.put("last_seen_ms", now);
        cv.put("rtt_ms", existing == null ? -1L : existing.rttMs);
        cv.put("pending_new_fp", "");

        db.beginTransaction();
        try {
            if (existing == null) {
                db.insertOrThrow("machines", null, cv);
            } else {
                int updated = db.update("machines", cv, "machine_id=? AND rev=?",
                        new String[]{machineId, String.valueOf(existing.rev)});
                if (updated != 1) throw new IOException("并发写入冲突，请重试");
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return getMachine(machineId);
    }

    // Called when a remote URL presents an unexpected machineId during health/machine check.
    public synchronized void flagFingerprintMismatch(String expectedMachineId, String observedMachineId) {
        SQLiteDatabase db = getWritableDatabase();
        markRetrustRequiredLocked(db, expectedMachineId, observedMachineId);
    }

    private void markRetrustRequiredLocked(SQLiteDatabase db, String machineId, String observedFp) {
        MachineRecord m = getMachineLocked(db, machineId);
        if (m == null) return;
        ContentValues cv = new ContentValues();
        cv.put("status", STATUS_RETRUST);
        cv.put("pending_new_fp", observedFp == null ? "" : observedFp);
        cv.put("rev", m.rev + 1);
        db.update("machines", cv, "machine_id=? AND rev=?", new String[]{machineId, String.valueOf(m.rev)});
        SafeLog.event("WARN", "fingerprint_mismatch", machineId, m.deviceId, "LOCAL", "/vault", 409, 0, "retrust_required");
    }

    // Freeze ONLY this machine on 401 device_revoked (P0-03). Other machines stay untouched.
    public synchronized boolean markRevoked(String machineId) {
        SQLiteDatabase db = getWritableDatabase();
        MachineRecord m = getMachineLocked(db, machineId);
        if (m == null) return false;
        ContentValues cv = new ContentValues();
        cv.put("status", STATUS_REVOKED);
        cv.put("rev", m.rev + 1);
        int n = db.update("machines", cv, "machine_id=? AND rev=?", new String[]{machineId, String.valueOf(m.rev)});
        SafeLog.event("WARN", "machine_revoked", machineId, m.deviceId, "LOCAL", "/vault", 401, 0, "device_revoked");
        return n == 1;
    }

    public synchronized void updateTelemetry(String machineId, String epoch, long rttMs, long lastSeenMs) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        if (epoch != null && !epoch.isEmpty()) cv.put("epoch", epoch);
        if (rttMs >= 0) cv.put("rtt_ms", rttMs);
        if (lastSeenMs > 0) cv.put("last_seen_ms", lastSeenMs);
        db.update("machines", cv, "machine_id=?", new String[]{machineId});
    }

    // Remove a single machine and destroy ONLY its Keystore keys, drafts, cursors, and outbox.
    public synchronized void removeMachine(String machineId) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("machines", "machine_id=?", new String[]{machineId});
            db.delete("cursors", "machine_id=?", new String[]{machineId});
            db.delete("outbox", "machine_id=?", new String[]{machineId});
            db.delete("drafts", "machine_id=?", new String[]{machineId});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        keyProvider.deleteMachineKeys(machineId);
    }

    public synchronized List<MachineRecord> listMachines() {
        List<MachineRecord> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT machine_id,url,pubkey_b64,alias,os,arch,device_id,acl_json,epoch,status,rev,paired_at_ms,last_seen_ms,rtt_ms,pending_new_fp "
                        + "FROM machines ORDER BY paired_at_ms ASC, machine_id ASC", null)) {
            while (c.moveToNext()) out.add(readMachine(c));
        }
        return out;
    }

    public synchronized MachineRecord getMachine(String machineId) {
        return getMachineLocked(getReadableDatabase(), machineId);
    }

    private MachineRecord getMachineLocked(SQLiteDatabase db, String machineId) {
        if (machineId == null || machineId.isEmpty()) return null;
        try (Cursor c = db.rawQuery(
                "SELECT machine_id,url,pubkey_b64,alias,os,arch,device_id,acl_json,epoch,status,rev,paired_at_ms,last_seen_ms,rtt_ms,pending_new_fp "
                        + "FROM machines WHERE machine_id=?", new String[]{machineId})) {
            return c.moveToFirst() ? readMachine(c) : null;
        }
    }

    private MachineRecord findByUrlLocked(SQLiteDatabase db, String url) {
        if (url == null || url.isEmpty()) return null;
        try (Cursor c = db.rawQuery(
                "SELECT machine_id,url,pubkey_b64,alias,os,arch,device_id,acl_json,epoch,status,rev,paired_at_ms,last_seen_ms,rtt_ms,pending_new_fp "
                        + "FROM machines WHERE url=? AND status != ?", new String[]{url, STATUS_REVOKED})) {
            return c.moveToFirst() ? readMachine(c) : null;
        }
    }

    private static MachineRecord readMachine(Cursor c) {
        return new MachineRecord(
                c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                c.getString(4), c.getString(5), c.getString(6), c.getString(7),
                c.getString(8), c.getString(9), c.getLong(10), c.getLong(11),
                c.getLong(12), c.getLong(13), c.getString(14)
        );
    }

    // Scoped SSE cursor persistence (P0-05)
    public synchronized void saveCursor(String machineId, String scope, String agent, String sessionId,
                                        String epoch, String seq, String scopeSeq) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("machine_id", machineId);
        cv.put("scope", scope == null ? "summary" : scope);
        cv.put("agent", agent == null ? "" : agent);
        cv.put("session_id", sessionId == null ? "" : sessionId);
        cv.put("epoch", epoch == null ? "0" : epoch);
        cv.put("seq", seq == null ? "0" : seq);
        cv.put("scope_seq", scopeSeq == null ? "0" : scopeSeq);
        cv.put("updated_at_ms", System.currentTimeMillis());
        db.insertWithOnConflict("cursors", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized CursorRecord getCursor(String machineId, String scope, String agent, String sessionId) {
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT machine_id,scope,agent,session_id,epoch,seq,scope_seq FROM cursors "
                        + "WHERE machine_id=? AND scope=? AND agent=? AND session_id=?",
                new String[]{machineId, scope == null ? "summary" : scope,
                        agent == null ? "" : agent, sessionId == null ? "" : sessionId})) {
            if (!c.moveToFirst()) return null;
            return new CursorRecord(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getString(4), c.getString(5), c.getString(6));
        }
    }

    // Encrypted per-(machineId, agent, sessionId) drafts & scroll anchor (P0-03)
    public synchronized void saveDraft(String machineId, String agent, String sessionId,
                                       String text, int scrollPos, int scrollTop) {
        if (machineId == null || machineId.isEmpty()) return;
        try {
            SecretKey key = keyProvider.getOrCreateAesKey(machineId);
            String sealed = (text == null || text.isEmpty()) ? "" : VaultCrypto.seal(key, machineId, "draft:" + agent + ":" + sessionId, text);
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("machine_id", machineId);
            cv.put("agent", agent == null ? "" : agent);
            cv.put("session_id", sessionId == null ? "" : sessionId);
            cv.put("sealed_text", sealed);
            cv.put("scroll_pos", scrollPos);
            cv.put("scroll_top", scrollTop);
            cv.put("updated_at_ms", System.currentTimeMillis());
            db.insertWithOnConflict("drafts", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            SafeLog.event("WARN", "draft_seal_failed", machineId, "", "LOCAL", "/vault/draft", 500, 0, "seal_error");
        }
    }

    public synchronized DraftRecord loadDraft(String machineId, String agent, String sessionId) {
        if (machineId == null || machineId.isEmpty()) return new DraftRecord("", 0, 0);
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT sealed_text, scroll_pos, scroll_top FROM drafts WHERE machine_id=? AND agent=? AND session_id=?",
                new String[]{machineId, agent == null ? "" : agent, sessionId == null ? "" : sessionId})) {
            if (!c.moveToFirst()) return new DraftRecord("", 0, 0);
            String sealed = c.getString(0);
            int pos = c.getInt(1), top = c.getInt(2);
            if (sealed == null || sealed.isEmpty()) return new DraftRecord("", pos, top);
            SecretKey key = keyProvider.getOrCreateAesKey(machineId);
            String pt = VaultCrypto.unseal(key, machineId, "draft:" + agent + ":" + sessionId, sealed);
            return new DraftRecord(pt, pos, top);
        } catch (Exception e) {
            SafeLog.event("WARN", "draft_unseal_failed", machineId, "", "LOCAL", "/vault/draft", 500, 0, "unseal_error");
            return new DraftRecord("", 0, 0);
        }
    }

    // Encrypted Outbox persistence BEFORE POST (P0-04)
    public synchronized void insertOutboxBeforePost(OutboxRow row) throws IOException {
        SQLiteDatabase db = getWritableDatabase();
        // Enforce queue limit per machine
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM outbox WHERE machine_id=? AND state IN ('pending_send','command-sent','accepted','unknown')",
                new String[]{row.machineId})) {
            if (c.moveToFirst() && c.getInt(0) >= MAX_OUTBOX_PER_MACHINE) {
                throw new IOException("当前机器待核对指令队列已满（上限 " + MAX_OUTBOX_PER_MACHINE + "）");
            }
        }
        String sealed = "";
        try {
            if (row.payloadJson != null && !row.payloadJson.isEmpty()) {
                SecretKey key = keyProvider.getOrCreateAesKey(row.machineId);
                sealed = VaultCrypto.seal(key, row.machineId, "outbox:" + row.commandId, row.payloadJson);
            }
        } catch (GeneralSecurityException e) {
            throw new IOException("加密发件箱失败");
        }
        ContentValues cv = new ContentValues();
        cv.put("command_id", row.commandId);
        cv.put("machine_id", row.machineId);
        cv.put("device_id", row.deviceId);
        cv.put("agent", row.agent);
        cv.put("session_id", row.sessionId);
        cv.put("action", row.action);
        cv.put("payload_sha256", row.payloadSha256);
        cv.put("sealed_payload", sealed);
        cv.put("state", row.state);
        cv.put("evidence_type", row.evidenceType == null ? "none" : row.evidenceType);
        cv.put("turn_id", row.turnId == null ? "" : row.turnId);
        cv.put("source_event_id", row.sourceEventId == null ? "" : row.sourceEventId);
        cv.put("error_code", row.errorCode == null ? "" : row.errorCode);
        cv.put("created_at_ms", row.createdAtMs);
        cv.put("updated_at_ms", row.updatedAtMs);
        db.insertWithOnConflict("outbox", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void updateOutboxReceipt(String commandId, String state, String evidenceType,
                                                String turnId, String sourceEventId, String errorCode) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("state", state);
        if (evidenceType != null) cv.put("evidence_type", evidenceType);
        if (turnId != null) cv.put("turn_id", turnId);
        if (sourceEventId != null) cv.put("source_event_id", sourceEventId);
        if (errorCode != null) cv.put("error_code", errorCode);
        cv.put("updated_at_ms", System.currentTimeMillis());
        db.update("outbox", cv, "command_id=?", new String[]{commandId});
    }

    public synchronized List<OutboxRow> listOutboxForSession(String machineId, String agent, String sessionId) {
        List<OutboxRow> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT command_id,machine_id,device_id,agent,session_id,action,payload_sha256,sealed_payload,state,evidence_type,turn_id,source_event_id,error_code,created_at_ms,updated_at_ms "
                        + "FROM outbox WHERE machine_id=? AND agent=? AND session_id=? ORDER BY created_at_ms DESC LIMIT 20",
                new String[]{machineId, agent, sessionId})) {
            while (c.moveToNext()) out.add(readOutboxRow(c));
        }
        return out;
    }

    public synchronized List<OutboxRow> listUnresolvedOutbox(String machineId) {
        List<OutboxRow> out = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT command_id,machine_id,device_id,agent,session_id,action,payload_sha256,sealed_payload,state,evidence_type,turn_id,source_event_id,error_code,created_at_ms,updated_at_ms "
                        + "FROM outbox WHERE machine_id=? AND state IN ('pending_send','command-sent','accepted','unknown') ORDER BY created_at_ms ASC",
                new String[]{machineId})) {
            while (c.moveToNext()) out.add(readOutboxRow(c));
        }
        return out;
    }

    private OutboxRow readOutboxRow(Cursor c) {
        String commandId = c.getString(0), machineId = c.getString(1);
        String sealed = c.getString(7);
        String payload = "";
        if (sealed != null && !sealed.isEmpty()) {
            try {
                SecretKey key = keyProvider.getOrCreateAesKey(machineId);
                payload = VaultCrypto.unseal(key, machineId, "outbox:" + commandId, sealed);
            } catch (Exception ignored) {}
        }
        return new OutboxRow(commandId, machineId, c.getString(2), c.getString(3), c.getString(4),
                c.getString(5), c.getString(6), payload, c.getString(8), c.getString(9),
                c.getString(10), c.getString(11), c.getString(12), c.getLong(13), c.getLong(14));
    }

    private static String getMeta(SQLiteDatabase db, String key) {
        try (Cursor c = db.rawQuery("SELECT v FROM meta WHERE k=?", new String[]{key})) {
            return c.moveToFirst() ? c.getString(0) : "";
        }
    }

    private static void putMeta(SQLiteDatabase db, String key, String val) {
        ContentValues cv = new ContentValues();
        cv.put("k", key);
        cv.put("v", val);
        db.insertWithOnConflict("meta", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }
}
