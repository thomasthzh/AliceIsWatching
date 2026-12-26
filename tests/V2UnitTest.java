package studio.prism.deck;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

// Pure-JVM executable v2.0 + v2.1 Native Art unit test suite.
// Exercises all P0-01..P0-08 invariants end-to-end on portable JDK 17 + android.jar + core-3.5.3.jar.
public final class V2UnitTest {
    private static int passed = 0;

    private static void assertTrue(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + name + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static byte[] extractRawEd25519Pub(KeyPair kp) {
        byte[] spki = kp.getPublic().getEncoded();
        assertEquals("Ed25519 SPKI length", 44, spki.length);
        return Arrays.copyOfRange(spki, 12, 44);
    }

    private static String buildSignedPairUri(KeyPair hostKp, String url, long expSec, String alias, String os) throws Exception {
        byte[] pkRaw = extractRawEd25519Pub(hostKp);
        String fp = PairUri.sha256Hex(pkRaw);
        String pkB64 = VaultCrypto.b64UrlEncode(pkRaw);
        byte[] nonceRaw = new byte[16];
        new SecureRandom().nextBytes(nonceRaw);
        String nonce = VaultCrypto.b64UrlEncode(nonceRaw);
        byte[] msg = PairUri.signingPayload(url, fp, nonce, expSec, alias, os);
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(hostKp.getPrivate());
        s.update(msg);
        String sigB64 = VaultCrypto.b64UrlEncode(s.sign());
        return "alicewatch://pair?v=2"
                + "&u=" + URLEncoder.encode(url, "UTF-8")
                + "&fp=" + fp
                + "&pk=" + pkB64
                + "&n=" + nonce
                + "&exp=" + expSec
                + "&a=" + URLEncoder.encode(alias, "UTF-8")
                + "&os=" + os
                + "&sig=" + sigB64;
    }

    private static void testEd25519AndPairUri() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        long now = 1766700000L;
        String url = "https://thzh-270kp.tailb8f499.ts.net";
        String uri = buildSignedPairUri(kp, url, now + 45, "Sensei-PC", "win");

        PairUri parsed = PairUri.parseAndVerify(uri, now, true);
        assertEquals("url", url, parsed.url);
        assertEquals("alias", "Sensei-PC", parsed.alias);
        assertEquals("os", "win", parsed.os);
        assertEquals("fp len", 64, parsed.machineId.length());

        try { PairUri.parseAndVerify(uri.replace("Sensei-PC", "Evil-PC"), now, true); throw new AssertionError("tamper"); } catch (IOException expected) { passed++; }
        try { PairUri.parseAndVerify(uri, now + 61, true); throw new AssertionError("expired"); } catch (IOException expected) { passed++; }
        String longTtlUri = buildSignedPairUri(kp, url, now + 300, "Sensei-PC", "win");
        try { PairUri.parseAndVerify(longTtlUri, now, true); throw new AssertionError("ttl>60"); } catch (IOException expected) { passed++; }
        try { PairUri.parseAndVerify(uri + "&os=mac", now, true); throw new AssertionError("dup param"); } catch (IOException expected) { passed++; }
        try { PairUri.canonicalHttpsUrl("http://thzh-270kp.tailb8f499.ts.net", true); throw new AssertionError("http"); } catch (IOException expected) { passed++; }
        try { PairUri.canonicalHttpsUrl("https://evil.example.com", true); throw new AssertionError("non-ts.net"); } catch (IOException expected) { passed++; }
        try { PairUri.canonicalHttpsUrl("https://evil@thzh-270kp.tailb8f499.ts.net", true); throw new AssertionError("userinfo"); } catch (IOException expected) { passed++; }

        assertEquals("Link.origin canonical", "https://my-pc.example.ts.net:8443", Link.origin("my-pc.example.ts.net:8443/"));
        try { Link.origin("http://localhost:47821"); throw new AssertionError("http origin"); } catch (IOException expected) { passed++; }

        String fp1 = "abcdef120000111122223333444455556666777788889999aaaabbbbccccdddd";
        String fp2 = "abcdef129999111122223333444455556666777788889999aaaabbbbccccdddd";
        assertEquals("short fp expands on collision", "abcdef120000", PairUri.shortFingerprint(fp1, Arrays.asList(fp1, fp2)));
        assertEquals("short fp 8 chars without collision", "abcdef12", PairUri.shortFingerprint(fp1, Collections.singletonList(fp1)));
    }

    private static void testZxingCamera2ReusableBufferRoundtrip() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();
        long now = 1766700000L;
        String uri1 = buildSignedPairUri(kp, "https://thzh-270kp.tailb8f499.ts.net", now + 50, "Workstation-1", "lin");
        String uri2 = buildSignedPairUri(kp, "https://thzh-270kp.tailb8f499.ts.net", now + 55, "Workstation-2", "mac");

        PairScanner.YuvScratchBuffer scratch = new PairScanner.YuvScratchBuffer();
        String d1 = encodeAndDecodeViaYuv(uri1, scratch);
        byte[] refAfter1 = scratch.tightY;
        String d2 = encodeAndDecodeViaYuv(uri2, scratch);
        byte[] refAfter2 = scratch.tightY;

        assertEquals("ZXing Y-plane decode #1", uri1, d1);
        assertEquals("ZXing Y-plane decode #2", uri2, d2);
        assertTrue("Reusable tightY scratch buffer identity preserved (0 frame alloc)", refAfter1 == refAfter2 && refAfter1 != null);
        assertEquals("Verified alias #2", "Workstation-2", PairUri.parseAndVerify(d2, now, true).alias);
    }

    private static String encodeAndDecodeViaYuv(String uri, PairScanner.YuvScratchBuffer scratch) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 4);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        BitMatrix bm = new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 320, 320, hints);

        int cropLeft = 16, cropTop = 12;
        int fullW = 360, fullH = 360, rowStride = 384;
        byte[] yPlane = scratch.ensureRaw(rowStride * fullH);
        Arrays.fill(yPlane, (byte) 0x80);
        for (int y = 0; y < bm.getHeight(); y++) {
            for (int x = 0; x < bm.getWidth(); x++) {
                yPlane[(cropTop + y) * rowStride + (cropLeft + x)] = bm.get(x, y) ? (byte) 0x10 : (byte) 0xF0;
            }
        }
        return PairScanner.decodeYuvPlane(yPlane, rowStride, fullW, fullH, cropLeft, cropTop, 320, 320, scratch);
    }

    private static void testVaultCryptoAadAndRandomIv() throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        SecretKey key = kg.generateKey();
        String midA = "1111111111111111111111111111111111111111111111111111111111111111";
        String midB = "2222222222222222222222222222222222222222222222222222222222222222";

        String s1 = VaultCrypto.seal(key, VaultCrypto.SCHEMA_VERSION, midA, "draft", "secret-draft", false);
        String s2 = VaultCrypto.seal(key, VaultCrypto.SCHEMA_VERSION, midA, "draft", "secret-draft", false);
        assertTrue("random 96-bit IV differs across seals", !s1.equals(s2));
        assertEquals("unseal matches", "secret-draft", VaultCrypto.unseal(key, midA, "draft", s1));
        try { VaultCrypto.unseal(key, midB, "draft", s1); throw new AssertionError("cross-machine AAD"); } catch (GeneralSecurityException expected) { passed++; }
        try { VaultCrypto.unseal(key, 1, midA, "draft", s1); throw new AssertionError("wrong schema AAD"); } catch (GeneralSecurityException expected) { passed++; }
    }

    private static void testSignerAndMonotonicClock() throws Exception {
        Signer.SoftwareP256Signer signer = Signer.SoftwareP256Signer.generate();
        String canonical = Signer.canonicalPathAndQuery("/v2/stream?sessionId=s1&scope=focus&agent=codex");
        assertEquals("canonical sorted query", "/v2/stream?agent=codex&scope=focus&sessionId=s1", canonical);

        byte[] body = "{\"action\":\"send\"}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> hdrs = Signer.signRequest(signer, "dev_12345678", "POST", "/v2/commands", body, 1766700000L, "nonce_abc123456789012");
        assertTrue("ECDSA P-256 verifies", Signer.verifyEcdsaP256(signer.publicKey(), "POST", "/v2/commands", 1766700000L,
                hdrs.get("X-AW-Nonce"), hdrs.get("X-AW-Body-SHA256"), hdrs.get("X-AW-Signature")));
        assertTrue("ECDSA P-256 rejects tampered path", !Signer.verifyEcdsaP256(signer.publicKey(), "POST", "/v2/devices", 1766700000L,
                hdrs.get("X-AW-Nonce"), hdrs.get("X-AW-Body-SHA256"), hdrs.get("X-AW-Signature")));

        Signer.MonotonicClock clock = new Signer.MonotonicClock();
        clock.calibrate(1766700000000L, 10000L);
        assertEquals("monotonic clock ignores wall jump", 1766700005000L, clock.nowServerMs(15000L, 9999999999999L));
        assertEquals("countdown remaining", 55000L, Signer.MonotonicClock.remainingMs(60000L, 10000L, 15000L));
        assertEquals("countdown format", "0:55", Signer.MonotonicClock.formatCountdown(55000L));
    }

    private static void testBlockStoreAndScrollAnchor() {
        BlockStore bs = new BlockStore();
        String frozenId = BlockStore.makeBlockId("i1", "0", 0);
        bs.commitBlock(new BlockStore.Block(0, frozenId, "i1", "t1", "assistant", "user", "markdown", true, "frozen", "", "", true, null, 1000));
        assertTrue("frozen block rejects delta", !bs.applyDelta("i1", "0", 0, "hack", 1001));
        assertEquals("frozen block text unchanged", "frozen", bs.findByBlockId(frozenId).text());

        assertTrue("tail delta 1", bs.applyDelta("i2", "a1", 0, "Hello ", 1002));
        assertTrue("tail delta 2", bs.applyDelta("i2", "a1", 0, "Sensei!", 1003));
        String tailId = BlockStore.makeBlockId("i2", "a1", 0);
        assertEquals("tail accumulated text", "Hello Sensei!", bs.findByBlockId(tailId).text());
        bs.commitBlock(new BlockStore.Block(0, tailId, "i2", "t2", "assistant", "user", "markdown", true, "Hello Sensei!", "", "", true, null, 1004));
        assertTrue("post-commit tail rejects further delta", !bs.applyDelta("i2", "a1", 0, "extra", 1005));

        for (int i = 0; i < 600; i++) {
            bs.commitBlock(new BlockStore.Block(0, "stress_" + i, "s_" + i, "", "assistant", "user", "markdown", true, "row " + i, "", "", true, null, 2000 + i));
        }
        assertEquals("live window bounded at MAX_LIVE_BLOCKS", BlockStore.MAX_LIVE_BLOCKS, bs.size());
        assertTrue("trimmed head sets hasEarlierHistory", bs.hasEarlierHistory());

        ScrollAnchor anchor = new ScrollAnchor(96);
        assertTrue("FOLLOW auto-scrolls", anchor.onIncomingDelta(1));
        anchor.onViewportMetrics(5, 50, 1200, 800);
        assertEquals("READING mode", ScrollAnchor.Mode.READING, anchor.mode());
        assertTrue("READING never auto-scrolls", !anchor.onIncomingDelta(3));
        assertEquals("unseen count", 3, anchor.unseenCount());
        int pos = 10, topPx = -42;
        for (int page = 0; page < 100; page++) {
            ScrollAnchor.AnchorPosition next = ScrollAnchor.adjustAfterPrepend(pos, topPx, 1, 32);
            pos = next.firstVisibleIndex;
            topPx = next.topOffsetPx;
        }
        assertEquals("100 prepends exact index", 10 + 3200, pos);
        assertEquals("100 prepends 0px drift", -42, topPx);
    }

    private static void testOutboxAndHonest3AxisStates() throws Exception {
        Outbox outbox = new Outbox(null);
        Outbox.Entry e = outbox.prepareBeforePost("m1", "d1", "codex", "s1", "send", "{\"text\":\"hi\"}", "cmd_test0001");
        assertEquals("initial state pending_send", Presence.ReceiptState.PENDING_SEND, e.state());
        try {
            outbox.prepareBeforePost("m1", "d1", "codex", "s1", "send", "{\"text\":\"DIFFERENT\"}", "cmd_test0001");
            throw new AssertionError("Should reject same commandId with different body");
        } catch (IOException expected) { passed++; }

        outbox.markUnknownAfterTransportDrop("cmd_test0001", "timeout");
        assertEquals("unknown state", Presence.ReceiptState.UNKNOWN, e.state());
        assertTrue("unknown never auto-retries", !e.canAutoRetry());
        assertTrue("needs receipt lookup", e.needsReceiptLookup());

        // P0-07 Honest 3-axis truth table: ZERO fake greens!
        for (Presence.TransportState ts : Presence.TransportState.values()) {
            assertTrue("transport " + ts + " never uses success green", ts.color != Tokens.SHELL_SUCCESS);
        }
        for (Presence.AgentControlState ac : Presence.AgentControlState.values()) {
            assertTrue("control " + ac + " never uses success green", ac.color != Tokens.SHELL_SUCCESS);
        }
        Set<String> receiptIcons = new HashSet<>();
        for (Presence.ReceiptState rs : Presence.ReceiptState.values()) {
            assertTrue("unique icon per ReceiptState: " + rs, receiptIcons.add(rs.icon));
            if (rs != Presence.ReceiptState.EXECUTED) {
                assertTrue("non-executed receipt " + rs + " never uses success green", rs.color != Tokens.SHELL_SUCCESS);
            }
        }
        assertEquals("queued downgraded", Presence.ReceiptState.ACCEPTED, Presence.effectiveReceiptState("executed", "queued", "t1", "ev1"));
        assertEquals("approval_recorded downgraded", Presence.ReceiptState.ACCEPTED, Presence.effectiveReceiptState("executed", "approval_recorded", "t1", "ev1"));
        assertEquals("hook_claimed downgraded", Presence.ReceiptState.ACCEPTED, Presence.effectiveReceiptState("executed", "hook_claimed", "t1", "ev1"));
        assertEquals("turn_interrupted -> INTERRUPTED", Presence.ReceiptState.INTERRUPTED, Presence.effectiveReceiptState("executed", "turn_interrupted", "t1", "ev1"));
        assertEquals("missing correlation downgraded", Presence.ReceiptState.ACCEPTED, Presence.effectiveReceiptState("executed", "turn_completed", "", "ev1"));
        assertEquals("corroborated turn_completed allowed executed", Presence.ReceiptState.EXECUTED, Presence.effectiveReceiptState("executed", "turn_completed", "t1", "ev1"));

        // P0-01 Neutral unknown OS (NEVER Windows!)
        assertEquals("unknown OS icon", "os_unknown", Presence.osIcon("freebsd"));
        assertEquals("null OS icon", "os_unknown", Presence.osIcon(null));
        assertEquals("unknown OS label", "未知系统", Presence.osLabel("haiku"));
        assertEquals("win OS icon", "os_win", Presence.osIcon("win"));
        assertEquals("mac OS icon", "os_mac", Presence.osIcon("mac"));
        assertEquals("lin OS icon", "os_lin", Presence.osIcon("lin"));
    }

    private static void testHoldApproveButtonAndComposerCta() {
        // P0-08 MotionPolicy never shortens 800ms safety hold
        assertEquals("reduced motion preserves 800ms hold", 800L, MotionPolicy.safetyHoldDurationMs(true));
        assertEquals("normal motion 800ms hold", 800L, MotionPolicy.safetyHoldDurationMs(false));

        // 799ms -> 0 submit; 800ms in-bounds UP -> 1 submit + SUBMITTED_PENDING_RECEIPT
        HoldApproveButton.HoldStateMachine fsm = new HoldApproveButton.HoldStateMachine(800L);
        fsm.bind("apr_1", "v1", 30000L, 1000L);
        assertTrue("down starts hold", fsm.onDown(0, 1000L));
        assertTrue("799ms up does NOT submit", !fsm.onUp(0, true, 1799L, true));
        assertEquals("back to idle after early release", HoldApproveButton.Phase.IDLE, fsm.phase());

        // Out-of-bounds slide cancels
        assertTrue("down #2", fsm.onDown(0, 2000L));
        fsm.onMove(0, false, 2600L);
        assertEquals("out of bounds cancels", HoldApproveButton.Phase.IDLE, fsm.phase());
        assertTrue("up after slide-out does NOT submit", !fsm.onUp(0, false, 2900L, true));

        // Multi-touch cancels
        assertTrue("down #3", fsm.onDown(0, 3000L));
        fsm.onPointerDownExtra();
        assertEquals("multi-touch cancels", HoldApproveButton.Phase.IDLE, fsm.phase());
        assertTrue("up after multi-touch does NOT submit", !fsm.onUp(0, true, 3900L, true));

        // Rebind on same approvalId NEVER extends deadline!
        fsm.bind("apr_1", "v1", 999999L, 4000L);
        assertEquals("rebind never extends deadline", 27000L, fsm.remainingDeadlineMs(4000L));

        // Full 800ms in-bounds release commits ONCE into SUBMITTED_PENDING_RECEIPT
        assertTrue("down #4", fsm.onDown(1, 5000L));
        fsm.onTick(5800L);
        assertEquals("ready to release at 800ms", HoldApproveButton.Phase.READY_TO_RELEASE, fsm.phase());
        assertTrue("800ms in-bounds UP commits", fsm.onUp(1, true, 5800L, true));
        assertEquals("post-commit is pending receipt", HoldApproveButton.Phase.SUBMITTED_PENDING_RECEIPT, fsm.phase());
        assertTrue("second down rejected after commit", !fsm.onDown(1, 6000L));

        // ComposerCta 5-state lock & version recheck
        ComposerCta cta = new ComposerCta();
        cta.update(ComposerCta.Action.SEND, 1L, "s1", true);
        assertTrue("cta down locks", cta.lockOnDown());
        cta.update(ComposerCta.Action.BLOCKED, 2L, "s1", false); // capability revoked mid-press!
        assertEquals("cta up rejected after mid-press revoke", null, cta.commitOnUp());
        cta.update(ComposerCta.Action.STEER, 3L, "s1", true);
        assertTrue("cta down locks steer", cta.lockOnDown());
        assertEquals("cta up commits steer", ComposerCta.Action.STEER, cta.commitOnUp());
    }

    private static void testFleetAndAttentionIsolation() {
        FleetStore fleet = new FleetStore();
        String mA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String mB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        fleet.upsertMachine(new FleetStore.MachineRuntime(mA, "Win-PC", "win", "https://win.ts.net"));
        fleet.upsertMachine(new FleetStore.MachineRuntime(mB, "Mac-Pro", "mac", "https://mac.ts.net"));

        FleetStore.SessionKey kA = new FleetStore.SessionKey(mA, "codex", "same-session-id");
        FleetStore.SessionKey kB = new FleetStore.SessionKey(mB, "codex", "same-session-id");
        fleet.upsertSession(new FleetStore.SessionEntry(kA, "Win Task", "C:\\repo", Presence.AgentControlState.LIVE_CONNECTED,
                Arrays.asList("read", "send"), 0, 0, false, "none", 2000L, "win-preview"));
        fleet.upsertSession(new FleetStore.SessionEntry(kB, "Mac Task", "/Users/s/repo", Presence.AgentControlState.LIVE_CONNECTED,
                Arrays.asList("read", "send"), 0, 0, false, "none", 3000L, "mac-preview"));
        for (int i = 0; i < 1000; i++) {
            assertEquals("win session isolated", "Win Task", fleet.getSession(kA).title);
            assertEquals("mac session isolated", "Mac Task", fleet.getSession(kB).title);
        }

        fleet.setSelectedMachineFilter(mA);
        fleet.setMachineTransport(mA, Presence.TransportState.OFFLINE, -1);
        assertEquals("offline never auto-switches", mA, fleet.selectedMachineFilter());

        fleet.updateAgentCapabilities(mA, "future_mystery_agent", Presence.AgentControlState.LIVE_CONNECTED,
                Arrays.asList("read", "send", "approve"));
        assertTrue("unknown agent cannot send", !fleet.getMachine(mA).hasCapability("future_mystery_agent", "send"));
        assertTrue("unknown agent can read", fleet.getMachine(mA).hasCapability("future_mystery_agent", "read"));

        AttentionStore att = new AttentionStore();
        AttentionStore.DedupKey d1 = new AttentionStore.DedupKey(mB, "codex", "s1", "ap1");
        AttentionStore.DedupKey d2 = new AttentionStore.DedupKey(mA, "codex", "s1", "ap1");
        att.upsert(new AttentionStore.Item(d1, AttentionStore.URGENCY_APPROVAL_NORMAL, "approval", "B", "rm", "/", "medium", "t1", "v1", 5000L, 50000L, 1000L, 1, "pending"));
        att.upsert(new AttentionStore.Item(d2, AttentionStore.URGENCY_APPROVAL_NORMAL, "approval", "A", "ls", "/", "medium", "t1", "v1", 5000L, 50000L, 1000L, 1, "pending"));
        att.upsert(new AttentionStore.Item(d2, AttentionStore.URGENCY_APPROVAL_NORMAL, "approval", "A-updated", "ls", "/", "medium", "t1", "v1", 5000L, 50000L, 1000L, 1, "pending"));
        List<AttentionStore.Item> sorted = att.sortedActive("", 2000L);
        assertEquals("deduped size", 2, sorted.size());
        assertEquals("deterministic sort machineId ASC", mA, sorted.get(0).key.machineId);
        assertEquals("updated title", "A-updated", sorted.get(0).title);
    }

    private static void testSseParserTokensWcagAndNativeArtContracts() throws Exception {
        StreamClient.SseLineParser p = new StreamClient.SseLineParser();
        StreamClient.SseFrame ka = p.feedLine(": keepalive 1766700001234");
        assertTrue("keepalive parsed", ka != null && ka.isKeepalive && ka.keepaliveServerMs == 1766700001234L);
        assertEquals("id buffered", null, p.feedLine("id: 4:1029:88"));
        assertEquals("event buffered", null, p.feedLine("event: delta"));
        assertEquals("data buffered", null, p.feedLine("data: {\"type\":\"delta\"}"));
        StreamClient.SseFrame ev = p.feedLine("");
        assertTrue("event emitted", ev != null && !ev.isKeepalive);
        StreamClient.ParsedCursor cur = StreamClient.ParsedCursor.parse(ev.id);
        assertEquals("cursor epoch", "4", cur.epoch);
        assertEquals("cursor seq", "1029", cur.seq);
        assertEquals("cursor scopeSeq", "88", cur.scopeSeq);

        // P0-06 All 6 palettes raw-float WCAG AA checks (sRGB 0.04045 + srcOver)
        Tokens.Palette[] palettes = {
            Tokens.SHELL, Tokens.CODEX, Tokens.ANTIGRAVITY, Tokens.DSH, Tokens.DSH_DARK, Tokens.UNKNOWN
        };
        for (Tokens.Palette pal : palettes) {
            assertTrue(pal.name + " ink/bg >= 4.5", Tokens.contrastRatio(pal.ink, pal.bg) >= 4.5);
            assertTrue(pal.name + " muted/bg >= 4.5", Tokens.contrastRatio(pal.muted, pal.bg) >= 4.5);
            assertTrue(pal.name + " muted/surface >= 4.5", Tokens.contrastRatio(pal.muted, pal.surface) >= 4.5);
            assertTrue(pal.name + " accent/bg >= 4.5", Tokens.contrastRatio(pal.accent, pal.bg) >= 4.5);
            assertTrue(pal.name + " edgeStrong/bg >= 3.0", Tokens.contrastRatio(pal.edgeStrong, pal.bg) >= 3.0);
            assertTrue(pal.name + " focusRing/bg >= 3.0", Tokens.contrastRatio(pal.focusRing, pal.bg) >= 3.0);
            assertTrue(pal.name + " diffAdd >= 4.5", Tokens.contrastRatio(pal.diffAddText, pal.diffAddBg) >= 4.5);
            assertTrue(pal.name + " diffDel >= 4.5", Tokens.contrastRatio(pal.diffDelText, pal.diffDelBg) >= 4.5);
        }

        // P0-02 IconGlyph reflection check: ZERO public Path fields or Path-returning methods!
        for (Field f : IconGlyph.class.getDeclaredFields()) {
            if (Modifier.isPublic(f.getModifiers())) {
                assertTrue("IconGlyph public field not Path: " + f.getName(), !f.getType().getName().contains("Path"));
            }
        }
        for (Method m : IconGlyph.class.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers())) {
                assertTrue("IconGlyph public method never returns Path: " + m.getName(), !m.getReturnType().getName().contains("Path"));
            }
        }
        // P0-02 IconGlyph runtime & reflection verification (70 icons, private Path, unknown_mark fallback)
        assertTrue("IconGlyph.count() >= 64", IconGlyph.count() >= 64);
        assertEquals("IconGlyph fallback is unknown_mark", "unknown_mark", IconGlyph.FALLBACK);
        assertEquals("IconGlyph unknown resolves to unknown_mark", "unknown_mark", IconGlyph.resolve("nonexistent_icon_xyz"));
        String[] requiredIcons = {
            "unknown_mark", "os_unknown", "os_win", "os_mac", "os_lin", "os_android",
            "back", "refresh", "stop", "work", "chats", "fleet", "qr", "scan",
            "bridge_live", "bridge_offline", "bridge_frozen", "dashed_ring",
            "pen_control", "eye_readonly", "hook", "send_plane", "tray",
            "check_circle", "circle_outline", "question_circle", "cross_circle",
            "broken_arc", "alert", "shield", "shield_alert", "radio_selected", "radio_empty",
            "task_doc", "plan_doc", "walkthrough_doc", "diff_badge", "terminal",
            "sun", "moon", "bolt", "arrow_up", "arrow_down", "chevron_right", "chevron_down",
            "external_link", "dot_unread"
        };
        for (String req : requiredIcons) {
            assertTrue("IconGlyph has required icon: " + req, IconGlyph.has(req));
        }

        // P0-01 Marks pure-Bezier runtime verification (neutral unknown fallback, centroid <= 0.5dp)
        assertEquals("Marks canonical alice", "alice", Marks.canonical("logo"));
        assertEquals("Marks canonical codex", "codex", Marks.canonical("Codex"));
        assertEquals("Marks canonical ag", "antigravity", Marks.canonical("ag"));
        assertEquals("Marks canonical dsh", "dsh", Marks.canonical("DSH"));
        assertEquals("Marks canonical unknown NEVER dsh", "unknown", Marks.canonical("mystery_xyz"));
        for (String mk : new String[]{"alice", "codex", "antigravity", "dsh", "unknown"}) {
            assertTrue("Marks optical centroid <= 0.5dp for " + mk, Marks.opticalCentroidErrorDp(mk) <= 0.5f);
        }

        // R2 Version single-source-of-truth gate (Tokens.APP_VERSION == AndroidManifest == art-assets.mjs)
        Path manifestPath = Paths.get(System.getProperty("alice.manifest", "android/AndroidManifest.xml"));
        String manifestXml = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
        java.util.regex.Matcher vm = java.util.regex.Pattern.compile("android:versionName=\"([^\"]+)\"").matcher(manifestXml);
        assertTrue("AndroidManifest has android:versionName", vm.find());
        assertEquals("Tokens.APP_VERSION matches AndroidManifest versionName", vm.group(1), Tokens.APP_VERSION);
        Path artAssetsPath = Paths.get(System.getProperty("alice.art_assets", "cordis-plugin/art-assets.mjs"));
        String artAssetsJs = new String(Files.readAllBytes(artAssetsPath), StandardCharsets.UTF_8);
        java.util.regex.Matcher am = java.util.regex.Pattern.compile("ART_ASSETS_VERSION\\s*=\\s*'([^']+)'").matcher(artAssetsJs);
        assertTrue("art-assets.mjs has ART_ASSETS_VERSION", am.find());
        assertEquals("Tokens.APP_VERSION matches art-assets.mjs ART_ASSETS_VERSION", am.group(1), Tokens.APP_VERSION);

        // P0-01..P0-05 Static source gate across android/src/*.java
        Path srcDir = Paths.get(System.getProperty("alice.android.src", "android/src"));
        assertTrue("android/src exists", Files.isDirectory(srcDir));
        String forbiddenUnicode = "\u2191\u2193\u2192\u2190\u203A\u2039\u2304\u2713\u25CB\u03DF\u2197\u25CF\u21B5";
        List<Path> javaFiles = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> st = Files.walk(srcDir)) {
            st.filter(x -> x.toString().endsWith(".java")).forEach(javaFiles::add);
        }
        assertTrue("java source count >= 34", javaFiles.size() >= 34);
        int iconPutCount = 0;
        for (Path jf : javaFiles) {
            String name = jf.getFileName().toString();
            String content = new String(Files.readAllBytes(jf), StandardCharsets.UTF_8);
            assertTrue(name + " has zero Marks.icon(", !content.contains("Marks.icon("));
            assertTrue(name + " has zero AgentKind glyph field ref", !java.util.regex.Pattern.compile("\\.glyph\\b").matcher(content).find());
            assertTrue(name + " has zero setFakeBoldText", !content.contains("setFakeBoldText"));
            assertTrue(name + " has zero WebView", !content.contains("WebView"));
            assertTrue(name + " has zero AndroidX", !content.contains("androidx.") && !content.contains("android.support."));
            assertTrue(name + " has zero hardcoded AliceIsWatching v2.1", !content.contains("AliceIsWatching v2.1"));
            assertTrue(name + " has zero hardcoded AliceIsWatching 2.1", !content.contains("AliceIsWatching 2.1"));
            assertTrue(name + " has zero hardcoded 扫码配对电脑（v2.0）", !content.contains("扫码配对电脑（v2.0）"));
            if ("Marks.java".equals(name)) {
                assertTrue("Marks.java has zero BitmapFactory", !content.contains("BitmapFactory") && !content.contains("Bitmap"));
                // Verify all 5 marks have centroid error <= 0.5dp baked in Marks.java
                java.util.regex.Matcher cm = java.util.regex.Pattern.compile("m\\.put\\(\"(alice|codex|antigravity|dsh|unknown)\", new Spec\\(ls, [^,]+, [^,]+, [^,]+, ([0-9.]+)f\\)\\)").matcher(content);
                int foundMarks = 0;
                while (cm.find()) {
                    float errDp = Float.parseFloat(cm.group(2));
                    assertTrue("Marks centroid <= 0.5dp for " + cm.group(1), errDp <= 0.5f);
                    foundMarks++;
                }
                assertEquals("all 5 pure-Bezier marks verified", 5, foundMarks);
            }
            if ("IconGlyph.java".equals(name)) {
                assertTrue("IconGlyph fallback is unknown_mark", content.contains("FALLBACK = \"unknown_mark\""));
                java.util.regex.Matcher im = java.util.regex.Pattern.compile("m\\.put\\(\"([a-z0-9_]+)\", ls\\)").matcher(content);
                while (im.find()) iconPutCount++;
            }
            if (!"Sample.java".equals(name)) {
                for (int i = 0; i < forbiddenUnicode.length(); i++) {
                    char bad = forbiddenUnicode.charAt(i);
                    assertTrue(name + " has zero decorative Unicode U+" + Integer.toHexString(bad), content.indexOf(bad) < 0);
                }
            }
        }
        assertTrue("IconGlyph has >= 64 icons (found " + iconPutCount + ")", iconPutCount >= 64);
    }

    public static void main(String[] args) throws Exception {
        testEd25519AndPairUri();
        testZxingCamera2ReusableBufferRoundtrip();
        testVaultCryptoAadAndRandomIv();
        testSignerAndMonotonicClock();
        testBlockStoreAndScrollAnchor();
        testOutboxAndHonest3AxisStates();
        testHoldApproveButtonAndComposerCta();
        testFleetAndAttentionIsolation();
        testSseParserTokensWcagAndNativeArtContracts();
        System.out.println("V2UnitTest PASS: " + passed + " assertions succeeded.");
    }
}
