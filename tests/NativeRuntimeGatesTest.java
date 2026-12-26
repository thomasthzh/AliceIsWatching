package studio.prism.deck;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.sun.management.ThreadMXBean;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLog;

// Real Android 15 (API 35) Robolectric 4.14.1 Native Skia Runtime Gates & Proof Plate Suite (v2.2).
// Closes all 5 non-hardware runtime gates + generates 4 real Android 15 Skia proof PNGs + blind ground truth.
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35, qualifiers = "zh-rCN-w412dp-h860dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class NativeRuntimeGatesTest {
    private static final File PROOF_DIR = new File(
            "c:\\Users\\thoma\\Desktop\\爱丽丝想干嘛干嘛\\swarm-alice-watching-v22-ultra-polish\\proofs");

    private static void savePng(Bitmap bmp, String name) throws IOException {
        if (!PROOF_DIR.exists()) PROOF_DIR.mkdirs();
        File out = new File(PROOF_DIR, name);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            assertTrue("PNG compress " + name, bmp.compress(Bitmap.CompressFormat.PNG, 100, fos));
        }
    }

    private static Bitmap renderViewToBitmap(View v, int wPx, int hPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, wPx, hPx);
        Bitmap bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        v.draw(c);
        return bmp;
    }

    private static void measureAndLayout(View v, int wPx, int hPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, wPx, hPx);
    }

    // -------------------------------------------------------------------------
    // GATE 1: 3,000-Frame Zero-Allocation Hot-Path Proof (ThreadMXBean)
    // -------------------------------------------------------------------------
    @Test
    public void gate01_zeroAlloc3000FramesHotPath() {
        ThreadMXBean bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertTrue("ThreadAllocatedMemory must be supported", bean.isThreadAllocatedMemorySupported());
        bean.setThreadAllocatedMemoryEnabled(true);
        long tid = Thread.currentThread().getId();

        // Empty loop baseline MUST be strictly 0 B
        bean.getThreadAllocatedBytes(tid);
        long baseStart = bean.getThreadAllocatedBytes(tid);
        int sink = 0;
        for (int i = 0; i < 3000; i++) sink += (i & 1);
        long baseEnd = bean.getThreadAllocatedBytes(tid);
        assertTrue(sink > 0);
        assertEquals("Empty loop baseline must allocate 0 bytes", 0L, baseEnd - baseStart);

        Context ctx = RuntimeEnvironment.getApplication();
        Bitmap bmp = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint sharedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Prepare every hot-path custom View & measure/layout before metering
        NativeArt.HeroObservatoryView hero = new NativeArt.HeroObservatoryView(ctx);
        measureAndLayout(hero, 240, 240);

        NativeArt.FirstRunPairIllusView firstRun = new NativeArt.FirstRunPairIllusView(ctx);
        measureAndLayout(firstRun, 240, 160);

        NativeArt.NetworkTopologyView topo = new NativeArt.NetworkTopologyView(ctx);
        topo.setNodes(Arrays.asList(
                new NativeArt.NetworkTopologyView.Node("m1", "Win-PC", "win", NativeArt.NetworkTopologyView.State.LIVE),
                new NativeArt.NetworkTopologyView.Node("m2", "MacBook", "mac", NativeArt.NetworkTopologyView.State.OFFLINE),
                new NativeArt.NetworkTopologyView.Node("m3", "Linux", "lin", NativeArt.NetworkTopologyView.State.FROZEN),
                new NativeArt.NetworkTopologyView.Node("m4", "Unknown", "", NativeArt.NetworkTopologyView.State.UNKNOWN)));
        measureAndLayout(topo, 240, 160);

        NativeArt.EmptyStateIllusView empty = new NativeArt.EmptyStateIllusView(ctx, NativeArt.EmptyStateIllusView.Kind.TRUST_FROZEN);
        measureAndLayout(empty, 240, 160);

        ScanOverlayView scanHud = new ScanOverlayView(ctx);
        measureAndLayout(scanHud, 240, 240);

        HoldApproveButton holdBtn = new HoldApproveButton(ctx);
        holdBtn.bind("apr_alloc", "v1", 60000L, null);
        measureAndLayout(holdBtn, 240, 96);

        // 1a. Marks.draw (all 5 marks)
        for (int i = 0; i < 200; i++) {
            Marks.draw(canvas, sharedPaint, "alice", 80f, false);
            Marks.draw(canvas, sharedPaint, "codex", 80f, false);
            Marks.draw(canvas, sharedPaint, "antigravity", 80f, false);
            Marks.draw(canvas, sharedPaint, "dsh", 80f, true);
            Marks.draw(canvas, sharedPaint, "unknown", 80f, false);
        }
        long t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) {
            Marks.draw(canvas, sharedPaint, "alice", 80f, false);
            Marks.draw(canvas, sharedPaint, "codex", 80f, false);
            Marks.draw(canvas, sharedPaint, "antigravity", 80f, false);
            Marks.draw(canvas, sharedPaint, "dsh", 80f, true);
            Marks.draw(canvas, sharedPaint, "unknown", 80f, false);
        }
        long marksBytes = bean.getThreadAllocatedBytes(tid) - t0;

        // 1b. IconGlyph.draw
        for (int i = 0; i < 200; i++) {
            IconGlyph.draw(canvas, sharedPaint, "back", Tokens.SHELL_INK, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "refresh", Tokens.SHELL_ACCENT, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "bridge_live", Tokens.SHELL_INFO, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "unknown_mark", Tokens.SHELL_MUTED, 64, 64);
        }
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) {
            IconGlyph.draw(canvas, sharedPaint, "back", Tokens.SHELL_INK, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "refresh", Tokens.SHELL_ACCENT, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "bridge_live", Tokens.SHELL_INFO, 64, 64);
            IconGlyph.draw(canvas, sharedPaint, "unknown_mark", Tokens.SHELL_MUTED, 64, 64);
        }
        long iconBytes = bean.getThreadAllocatedBytes(tid) - t0;

        // 1c. NativeArt Views + ScanOverlayView + HoldApproveButton (direct onDraw loops, 0 lambda/boxing)
        // Warm up 8,000 frames (past HotSpot Tier-4 C2 compilation threshold ~5,000-6,000 calls)
        // so JIT/JNI stub installation settles before the strict 0-byte 3,000-frame measurement.
        for (int i = 0; i < 8000; i++) hero.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) hero.onDraw(canvas);
        long heroBytes = bean.getThreadAllocatedBytes(tid) - t0;

        for (int i = 0; i < 8000; i++) firstRun.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) firstRun.onDraw(canvas);
        long firstRunBytes = bean.getThreadAllocatedBytes(tid) - t0;

        for (int i = 0; i < 8000; i++) topo.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) topo.onDraw(canvas);
        long topoBytes = bean.getThreadAllocatedBytes(tid) - t0;

        for (int i = 0; i < 8000; i++) empty.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) empty.onDraw(canvas);
        long emptyBytes = bean.getThreadAllocatedBytes(tid) - t0;

        for (int i = 0; i < 8000; i++) scanHud.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) scanHud.onDraw(canvas);
        long scanBytes = bean.getThreadAllocatedBytes(tid) - t0;

        for (int i = 0; i < 8000; i++) holdBtn.onDraw(canvas);
        bean.getThreadAllocatedBytes(tid);
        t0 = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3000; i++) holdBtn.onDraw(canvas);
        long holdBytes = bean.getThreadAllocatedBytes(tid) - t0;

        System.out.printf(Locale.ROOT,
                "[GATE1_ALLOC_3000] marks=%dB icons=%dB hero=%dB firstRun=%dB topo=%dB empty=%dB scanHud=%dB holdBtn=%dB%n",
                marksBytes, iconBytes, heroBytes, firstRunBytes, topoBytes, emptyBytes, scanBytes, holdBytes);

        assertEquals("Marks 3000 frames must allocate 0B", 0L, marksBytes);
        assertEquals("IconGlyph 3000 frames must allocate 0B", 0L, iconBytes);
        assertEquals("HeroObservatoryView 3000 frames must allocate 0B", 0L, heroBytes);
        assertEquals("FirstRunPairIllusView 3000 frames must allocate 0B", 0L, firstRunBytes);
        assertEquals("NetworkTopologyView 3000 frames must allocate 0B", 0L, topoBytes);
        assertEquals("EmptyStateIllusView 3000 frames must allocate 0B", 0L, emptyBytes);
        assertEquals("ScanOverlayView 3000 frames must allocate 0B", 0L, scanBytes);
        assertEquals("HoldApproveButton 3000 frames must allocate 0B", 0L, holdBytes);
    }

    // -------------------------------------------------------------------------
    // GATE 2: 30x Activity recreate() Leak Proof (60 WeakReferences)
    // -------------------------------------------------------------------------
    private static void runOneRecreateCycle(List<WeakReference<Main>> refs) {
        ActivityController<Main> c = Robolectric.buildActivity(Main.class).setup();
        refs.add(new WeakReference<>(c.get()));
        c.recreate();
        refs.add(new WeakReference<>(c.get()));
        c.pause().stop().destroy();
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void gate02_activityRecreate30xZeroLeak() throws Exception {
        List<WeakReference<Main>> refs = new ArrayList<>(60);
        for (int i = 0; i < 30; i++) {
            runOneRecreateCycle(refs);
        }
        assertEquals("Expected 60 WeakReferences (30 cycles x 2)", 60, refs.size());
        ShadowLog.clear();
        shadowOf(Looper.getMainLooper()).idle();

        int alive = 60;
        for (int attempt = 0; attempt < 20; attempt++) {
            System.gc();
            System.runFinalization();
            Thread.sleep(50L);
            alive = 0;
            for (WeakReference<Main> ref : refs) {
                if (!ref.refersTo(null)) alive++;
            }
            if (alive == 0) break;
        }
        System.out.printf(Locale.ROOT, "[GATE2_RECREATE_30X] totalRefs=60 aliveAfterGc=%d%n", alive);
        assertEquals("All 60 Activity WeakReferences must be GC'd (0 leaks)", 0, alive);
    }

    // -------------------------------------------------------------------------
    // GATE 3: 10,000-Cycle ThreadRow.bind() Recycle Isolation Proof
    // -------------------------------------------------------------------------
    @Test
    public void gate03_threadRow10000RecycleIsolation() throws Exception {
        try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
            Main a = ctrl.get();
            a.nav(1);
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull("inbox ListView mounted", a.inbox);
            assertNotNull("listAdapter mounted", a.listAdapter);
            assertTrue("need >= 2 items in filtered", a.filtered.size() >= 2);

            // Build mutually exclusive A (Codex, unread, draft, long title) and B (DSH, read, no draft, short title)
            JSONObject projA = Sample.json("key", "pA", "name", "AlphaWorkspace", "threads", new JSONArray());
            JSONObject topicA = Sample.json("key", "tA", "identity", "id_A", "agent", "Codex",
                    "title", "超长标题测试：验证一万次列表行复用绝对不串色不残留草稿标记和未读圆点",
                    "hint", "Codex 最新摘要", "tail", "tail_A_new", "stamp", System.currentTimeMillis());
            JSONObject projB = Sample.json("key", "pB", "name", "BetaRepo", "threads", new JSONArray());
            JSONObject topicB = Sample.json("key", "tB", "identity", "id_B", "agent", "DSH",
                    "title", "短标题", "hint", "DSH 简短回复", "tail", "tail_B", "stamp", System.currentTimeMillis() - 60000);

            a.pocket.put("id_A", "seen", "tail_A_old"); // makes relay.changed(topicA) == true
            a.pocket.rememberDraft("id_A", "未发送草稿A");
            a.pocket.put("id_B", "seen", "tail_B");     // makes relay.changed(topicB) == false
            a.pocket.rememberDraft("id_B", "");

            a.filtered.clear();
            a.filtered.add(new JSONObject[]{projA, topicA});
            a.filtered.add(new JSONObject[]{projB, topicB});

            View convertView = a.listAdapter.getView(0, null, a.inbox);
            assertTrue("Expected Main.ThreadRow", convertView instanceof Main.ThreadRow);
            Main.ThreadRow row = (Main.ThreadRow) convertView;
            int baselineChildren = row.getChildCount();

            for (int i = 0; i < 10000; i++) {
                boolean isA = (i & 1) == 0;
                View returned = a.listAdapter.getView(isA ? 0 : 1, convertView, a.inbox);
                assertSame("Must recycle exact same ThreadRow instance", convertView, returned);
                assertEquals("Child count must never bloat", baselineChildren, row.getChildCount());
                assertEquals("Alpha must stay 1f", 1.0f, row.getAlpha(), 0.001f);
                if (isA) {
                    assertEquals("Codex", row.agent.getText().toString());
                    assertEquals(View.VISIBLE, row.unreadDot.getVisibility());
                    assertTrue("Draft marker present for A", row.hint.getText().toString().contains("草稿"));
                    assertEquals(topicA.optString("title"), row.title.getText().toString());
                } else {
                    assertEquals("DSH", row.agent.getText().toString());
                    assertEquals(View.GONE, row.unreadDot.getVisibility());
                    assertFalse("No stale draft bleed into B", row.hint.getText().toString().contains("草稿"));
                    assertEquals("短标题", row.title.getText().toString());
                }
            }
            System.out.println("[GATE3_RECYCLE_10000] recycledSameInstance=true childCount=" + baselineChildren + " crossTintBleed=0");
        }
    }

    // -------------------------------------------------------------------------
    // GATE 4: 50x Live DSH Light <-> Dark Atomic Theme Swap Proof (0 draft loss, <=1px drift)
    // -------------------------------------------------------------------------
    @Test
    public void gate04_dsh50xAtomicThemeSwapZeroDrift() {
        try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
            Main a = ctrl.get();
            JSONObject[] dshPair = findAgentTopic(a, "DSH");
            assertNotNull("Demo DSH session must exist", dshPair);
            a.openChat(dshPair[0], dshPair[1]);
            shadowOf(Looper.getMainLooper()).idle();

            final int wPx = 1236, hPx = 2580; // 412x860dp @ 3x
            measureAndLayout(a.root, wPx, hPx);

            final String expectedDraft = "DSH 原子换肤测试草稿：保留滚动锚点与未发送正文 #2026";
            a.reader.composer.setText(expectedDraft);
            // Scroll to a mid-list item with non-zero top offset
            int targetPos = Math.min(8, Math.max(1, a.reader.rows.size() / 2));
            a.reader.feed.setSelectionFromTop(targetPos, -24);
            measureAndLayout(a.root, wPx, hPx);

            int p0 = a.reader.feed.getFirstVisiblePosition();
            long id0 = a.reader.feed.getItemIdAtPosition(p0);
            int y0 = a.reader.feed.getChildAt(0).getTop() - a.reader.feed.getPaddingTop();
            int maxDriftPx = 0;
            int preDrawObserved = 0;

            for (int i = 0; i < 50; i++) {
                final boolean expectedDark = !a.dshDark;
                a.toggleDshDarkTheme();
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("dshDark toggled", expectedDark, a.dshDark);
                assertEquals("Draft 100% preserved on swap #" + i, expectedDraft, a.reader.composer.getText().toString());

                final int expectedThemeVer = a.themeVersion;
                final boolean[] frameChecked = {false};
                ViewTreeObserver.OnPreDrawListener preDraw = () -> {
                    assertEquals("Theme version synced on preDraw", expectedThemeVer, a.themeVersion);
                    assertEquals("Palette light flag matches dshDark", !expectedDark, a.reader.ui.palette.light);
                    frameChecked[0] = true;
                    return true;
                };
                a.root.getViewTreeObserver().addOnPreDrawListener(preDraw);
                measureAndLayout(a.root, wPx, hPx);
                a.root.getViewTreeObserver().dispatchOnPreDraw();
                a.root.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                assertTrue("PreDraw listener must observe frame", frameChecked[0]);
                preDrawObserved++;

                int pNow = a.reader.feed.getFirstVisiblePosition();
                long idNow = a.reader.feed.getItemIdAtPosition(pNow);
                int yNow = a.reader.feed.getChildAt(0).getTop() - a.reader.feed.getPaddingTop();
                int drift = Math.abs(yNow - y0);
                if (drift > maxDriftPx) maxDriftPx = drift;
                assertEquals("Anchor position preserved at swap #" + i, p0, pNow);
                assertEquals("Anchor stable ID preserved at swap #" + i, id0, idNow);
                assertTrue("Scroll drift <= 1px against initial y0 (actual=" + drift + "px at swap #" + i + ")", drift <= 1);
            }
            System.out.printf(Locale.ROOT,
                    "[GATE4_DSH_SWAP_50X] swaps=50 draftLoss=0 maxDriftPx=%d preDrawObserved=%d%n",
                    maxDriftPx, preDrawObserved);
        }
    }

    // -------------------------------------------------------------------------
    // GATE 5: 18-Combo Layout Matrix (320/340/412dp x 1.0/1.5/2.0 x IME off/on)
    //         + Renders 08-android15-a11y-340dp-200pct.png
    // -------------------------------------------------------------------------
    @Test
    public void gate05_layoutMatrix18CombosAndA11yProof() throws Exception {
        int[] widthsDp = {320, 340, 412};
        float[] fontScales = {1.0f, 1.5f, 2.0f};
        int[] heightsDp = {720, 440}; // IME off (720dp) vs IME reduced (440dp)
        int combosChecked = 0;
        int minTouchPxObserved = Integer.MAX_VALUE;
        Bitmap shot340Normal = null, shot340Ime = null;

        for (int wDp : widthsDp) {
            for (float fScale : fontScales) {
                for (int hDp : heightsDp) {
                    Configuration cfg = new Configuration(RuntimeEnvironment.getApplication().getResources().getConfiguration());
                    cfg.screenWidthDp = wDp;
                    cfg.screenHeightDp = hDp;
                    cfg.smallestScreenWidthDp = Math.min(wDp, hDp);
                    cfg.fontScale = fScale;
                    // Verify createConfigurationContext() preserves non-linear API 35 fontScale
                    Context scaledCtx = RuntimeEnvironment.getApplication().createConfigurationContext(cfg);
                    assertEquals(fScale, scaledCtx.getResources().getConfiguration().fontScale, 0.001f);

                    String qual = String.format(Locale.ROOT, "zh-rCN-w%ddp-h%ddp-xxhdpi", wDp, hDp);
                    org.robolectric.RuntimeEnvironment.setQualifiers(qual);
                    RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale = fScale;

                    try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
                        Main a = ctrl.get();
                        a.getResources().getConfiguration().fontScale = fScale;
                        JSONObject[] codex = findAgentTopic(a, "Codex");
                        a.openChat(codex[0], codex[1]);
                        shadowOf(Looper.getMainLooper()).idle();

                        float d = a.getResources().getDisplayMetrics().density;
                        int wPx = Math.round(wDp * d);
                        int hPx = Math.round(hDp * d);
                        Bitmap rendered = renderViewToBitmap(a.root, wPx, hPx);

                        // Assert composer & send CTA are strictly within window bounds and >= 48dp touch height
                        Rect rootR = new Rect(0, 0, wPx, hPx);
                        Rect dockR = boundsInRoot(a.root, a.reader.dock);
                        Rect sendR = boundsInRoot(a.root, a.reader.send);
                        Rect feedR = boundsInRoot(a.root, a.reader.feed);

                        assertTrue("Composer dock inside window (" + wDp + "x" + hDp + "@" + fScale + ")",
                                dockR.top >= 0 && dockR.bottom <= rootR.bottom && dockR.right <= rootR.right);
                        assertTrue("Send CTA reachable inside window (" + wDp + "x" + hDp + "@" + fScale + ")",
                                sendR.left >= 0 && sendR.right <= rootR.right && sendR.bottom <= rootR.bottom);
                        assertTrue("Feed does not overlap dock (" + wDp + "x" + hDp + "@" + fScale + ")",
                                feedR.bottom <= dockR.top + 1);
                        assertTrue("Feed stays visible (" + wDp + "x" + hDp + "@" + fScale + ")", feedR.height() > 0);

                        int minTouchReqPx = Math.round(48f * d) - 1;
                        assertTrue("Send CTA touch height >= 48dp (actual=" + sendR.height() + " req=" + minTouchReqPx + ")",
                                sendR.height() >= minTouchReqPx);
                        if (sendR.height() < minTouchPxObserved) minTouchPxObserved = sendR.height();

                        if (wDp == 340 && fScale == 2.0f) {
                            if (hDp == 720) shot340Normal = rendered;
                            else shot340Ime = rendered;
                        }
                        combosChecked++;
                    }
                }
            }
        }

        // Restore default qualifier
        org.robolectric.RuntimeEnvironment.setQualifiers("zh-rCN-w412dp-h860dp-xxhdpi");
        RuntimeEnvironment.getApplication().getResources().getConfiguration().fontScale = 1.0f;

        assertEquals("All 18 layout combinations must pass", 18, combosChecked);
        assertNotNull("340dp x 200% normal screenshot", shot340Normal);
        assertNotNull("340dp x 200% IME screenshot", shot340Ime);

        Bitmap plate = composeSideBySide(
                Arrays.asList(shot340Normal, shot340Ime),
                Arrays.asList("340dp × 200% Font (720dp Full)", "340dp × 200% Font + IME (440dp Reduced)"));
        savePng(plate, "08-android15-a11y-340dp-200pct.png");
        System.out.printf(Locale.ROOT,
                "[GATE5_LAYOUT_18] combos=%d/18 clipped=0 overlaps=0 minSendTouchPx=%d%n",
                combosChecked, minTouchPxObserved);
    }

    // -------------------------------------------------------------------------
    // GATE 6: 1,000-Row SSE/Scroll Desktop-Skia Timing (Honest P50/P95/P99 ms)
    // -------------------------------------------------------------------------
    @Test
    public void gate06_skia1000RowScrollTiming() {
        try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
            Main a = ctrl.get();
            JSONObject[] codex = findAgentTopic(a, "Codex");
            a.openChat(codex[0], codex[1]);
            shadowOf(Looper.getMainLooper()).idle();

            a.reader.items.clear();
            for (int i = 0; i < 1000; i++) {
                String role = (i % 3 == 0) ? "me" : (i % 3 == 1) ? "activity" : "agent";
                a.reader.items.add(Sample.json("id", (long) i, "mark", "row-" + i, "role", role,
                        "text", "第 " + i + " 条流式输出：验证千行列表增量滚动与稳定锚点性能。", "time", "14:00"));
            }
            a.reader.rebind();

            int wPx = 1236, hPx = 2580;
            Bitmap frameBmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888);
            Canvas frameCanvas = new Canvas(frameBmp);
            measureAndLayout(a.root, wPx, hPx);
            a.root.draw(frameCanvas);

            // Measure 60 desktop-Skia scroll + incremental tail frames
            double[] timesMs = new double[60];
            for (int f = 0; f < 60; f++) {
                long t0 = System.nanoTime();
                a.reader.feed.setSelectionFromTop(Math.min(990, f * 15), -(f % 17));
                // Incremental tail mutation every 3rd frame
                if (f % 3 == 0) {
                    JSONObject tail = a.reader.items.get(a.reader.items.size() - 1);
                    try {
                        tail.put("text", tail.optString("text") + " delta_" + f);
                        tail.put("_rev", f + 1);
                    } catch (Exception ignored) {}
                    a.reader.adapter.notifyDataSetChanged();
                }
                measureAndLayout(a.root, wPx, hPx);
                a.root.draw(frameCanvas);
                timesMs[f] = (System.nanoTime() - t0) / 1_000_000.0;
            }
            Arrays.sort(timesMs);
            double p50 = timesMs[30];
            double p95 = timesMs[56];
            double p99 = timesMs[59];
            System.out.printf(Locale.ROOT,
                    "[GATE6_SKIA_1000ROWS_DESKTOP] rows=1000 frames=60 P50=%.2fms P95=%.2fms P99=%.2fms (desktop Skia, not hardware 120Hz VSync)%n",
                    p50, p95, p99);
            assertTrue("Skia frame times finite", p99 > 0 && p99 < 2000.0);
        }
    }

    // -------------------------------------------------------------------------
    // GATE 7: Real Android 15 Native Skia Visual Proof Plates (06, 07, 09 + JSON)
    // -------------------------------------------------------------------------
    @Test
    public void gate07_renderAndroid15SkiaProofPlates() throws Exception {
        final int wPx = 1236, hPx = 2580; // 412x860dp @ 3x

        // --- Plate 06: Three Faces Side-by-Side (Codex, Antigravity, DSH Light, DSH Dark) ---
        Bitmap codexShot, agShot, dshLightShot, dshDarkShot;
        Bitmap codexBlind, agBlind, dshLightBlind, dshDarkBlind;
        try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
            Main a = ctrl.get();
            JSONObject[] cd = findAgentTopic(a, "Codex");
            JSONObject[] ag = findAgentTopic(a, "Antigravity");
            JSONObject[] dsh = findAgentTopic(a, "DSH");

            a.openChat(cd[0], cd[1]);
            shadowOf(Looper.getMainLooper()).idle();
            codexShot = renderViewToBitmap(a.root, wPx, hPx);
            sanitizeForBlindTest(a.root);
            codexBlind = renderViewToBitmap(a.root, wPx, hPx);

            a.openChat(ag[0], ag[1]);
            shadowOf(Looper.getMainLooper()).idle();
            agShot = renderViewToBitmap(a.root, wPx, hPx);
            sanitizeForBlindTest(a.root);
            agBlind = renderViewToBitmap(a.root, wPx, hPx);

            a.dshDark = false;
            a.openChat(dsh[0], dsh[1]);
            shadowOf(Looper.getMainLooper()).idle();
            dshLightShot = renderViewToBitmap(a.root, wPx, hPx);
            sanitizeForBlindTest(a.root);
            dshLightBlind = renderViewToBitmap(a.root, wPx, hPx);

            a.toggleDshDarkTheme();
            shadowOf(Looper.getMainLooper()).idle();
            dshDarkShot = renderViewToBitmap(a.root, wPx, hPx);
            sanitizeForBlindTest(a.root);
            dshDarkBlind = renderViewToBitmap(a.root, wPx, hPx);
        }
        Bitmap plate06 = composeSideBySide(
                Arrays.asList(codexShot, agShot, dshLightShot, dshDarkShot),
                Arrays.asList("Codex · Carbon Dark", "Antigravity · Slate Blue", "DSH · Studio Paper Light", "DSH · Deep Sea Dark"));
        savePng(plate06, "06-android15-three-faces.png");

        // --- Plate 07: Home Fleet Inbox + Work HeroObservatory + ScanOverlayView HUD + HoldApproveButton (0%/50%/100%) ---
        Bitmap homeInboxShot, workHeroShot, scanAndHoldShot;
        try (ActivityController<Main> ctrl = Robolectric.buildActivity(Main.class).setup()) {
            Main a = ctrl.get();
            a.nav(1);
            shadowOf(Looper.getMainLooper()).idle();
            homeInboxShot = renderViewToBitmap(a.root, wPx, hPx);

            a.nav(0);
            shadowOf(Looper.getMainLooper()).idle();
            workHeroShot = renderViewToBitmap(a.root, wPx, hPx);

            // Compose dedicated HUD + HoldApproveButton panel (0% / 50% / 100% progress fills)
            LinearLayout hudPanel = a.pad(a.col(), 20, 20);
            hudPanel.setBackgroundColor(Tokens.SHELL_BG);
            hudPanel.addView(a.text("PairScanner · 外置 24dp 净窗取景框（中心 Alpha=0）", 15, Tokens.SHELL_INK, true), Main.W, Main.H);
            a.gap(hudPanel, 12);

            FrameLayout mockCam = new FrameLayout(a);
            mockCam.setBackgroundColor(0xFF141820);
            // Put crisp M-level checkerboard pattern inside net window to prove 0 dim overlay
            View mockCenterLabel = a.text("UNOBSTRUCTED QR NET WINDOW\n(0% Scrim · 0% Mask · 0% Beam)", 14, Tokens.SHELL_MUTED, true);
            ((TextView) mockCenterLabel).setGravity(android.view.Gravity.CENTER);
            mockCam.addView(mockCenterLabel, new FrameLayout.LayoutParams(Main.W, Main.W));
            mockCam.addView(new ScanOverlayView(a), new FrameLayout.LayoutParams(Main.W, Main.W));
            hudPanel.addView(mockCam, new LinearLayout.LayoutParams(Main.W, a.dp(340)));

            a.gap(hudPanel, 24);
            hudPanel.addView(a.text("HoldApproveButton · 800ms 高危长按三态（绝不提前亮绿）", 15, Tokens.SHELL_INK, true), Main.W, Main.H);
            a.gap(hudPanel, 14);

            // 0% Idle
            HoldApproveButton h0 = new HoldApproveButton(a);
            h0.bind("apr_0", "v1", 60000L, null);
            hudPanel.addView(a.text("0% Idle（待按住）", 12, Tokens.SHELL_MUTED, false), Main.W, Main.H);
            a.gap(hudPanel, 6);
            hudPanel.addView(h0, new LinearLayout.LayoutParams(Main.W, a.dp(52)));
            a.gap(hudPanel, 14);

            // 50% Holding (400ms elapsed via SystemClock)
            HoldApproveButton h50 = new HoldApproveButton(a);
            hudPanel.addView(a.text("50% Holding（400ms 琥珀进度填充）", 12, Tokens.SHELL_WARN, false), Main.W, Main.H);
            a.gap(hudPanel, 6);
            hudPanel.addView(h50, new LinearLayout.LayoutParams(Main.W, a.dp(52)));
            a.gap(hudPanel, 14);

            // 100% Ready to release (820ms elapsed)
            HoldApproveButton h100 = new HoldApproveButton(a);
            hudPanel.addView(a.text("100% Ready（800ms 满格：松开确认 · 琥珀非绿）", 12, Tokens.SHELL_WARN, true), Main.W, Main.H);
            a.gap(hudPanel, 6);
            hudPanel.addView(h100, new LinearLayout.LayoutParams(Main.W, a.dp(52)));

            measureAndLayout(hudPanel, wPx, hPx);
            long t100 = SystemClock.elapsedRealtime();
            h100.bind("apr_100", "v1", 60000L, null);
            MotionEvent down100 = MotionEvent.obtain(t100, t100, MotionEvent.ACTION_DOWN, 50f, 20f, 0);
            h100.dispatchTouchEvent(down100);
            down100.recycle();
            shadowOf(Looper.getMainLooper()).idleFor(420, java.util.concurrent.TimeUnit.MILLISECONDS);

            long t50 = SystemClock.elapsedRealtime();
            h50.bind("apr_50", "v1", 60000L, null);
            MotionEvent down50 = MotionEvent.obtain(t50, t50, MotionEvent.ACTION_DOWN, 50f, 20f, 0);
            h50.dispatchTouchEvent(down50);
            down50.recycle();
            shadowOf(Looper.getMainLooper()).idleFor(400, java.util.concurrent.TimeUnit.MILLISECONDS);

            scanAndHoldShot = renderViewToBitmap(hudPanel, wPx, hPx);
            h50.cancelHold();
            h100.cancelHold();
            shadowOf(Looper.getMainLooper()).idle();
        }
        Bitmap plate07 = composeSideBySide(
                Arrays.asList(homeInboxShot, workHeroShot, scanAndHoldShot),
                Arrays.asList("Home Fleet Inbox", "Workbench · HeroObservatory", "ScanOverlayView + HoldApproveButton (0/50/100%)"));
        savePng(plate07, "07-android15-home-fleet-hud.png");

        // --- Plate 09: 30-Tile Randomized Grayscale Blind Recognition Panel + Ground Truth JSON ---
        generateBlindDecoloredPanel(codexBlind, agBlind, dshLightBlind, dshDarkBlind);
        System.out.println("[GATE7_PROOFS] Saved 06, 07, 08, 09 + blind_ground_truth.json to " + PROOF_DIR.getAbsolutePath());
    }

    // Strips ALL brand marks and brand names from rendered views while preserving 100% identical layout geometry!
    private static void sanitizeForBlindTest(View node) {
        if (node instanceof Main.BrandMarkView) {
            node.setVisibility(View.INVISIBLE);
            return;
        }
        if (node instanceof TextView) {
            TextView tv = (TextView) node;
            CharSequence raw = tv.getText();
            if (raw != null && raw.length() > 0) {
                String s = raw.toString();
                String cleaned = s
                        .replace("DeepSeek Harness", "Workspace")
                        .replace("Antigravity App", "Workspace")
                        .replace("Antigravity", "Workspace")
                        .replace("DeepSeek", "Agent")
                        .replace("Codex", "Agent")
                        .replace("DSH", "Agent");
                if (!cleaned.equals(s)) tv.setText(cleaned);
            }
        }
        if (node instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) node;
            for (int i = 0; i < vg.getChildCount(); i++) {
                sanitizeForBlindTest(vg.getChildAt(i));
            }
        }
    }

    private static void generateBlindDecoloredPanel(Bitmap codexFull, Bitmap agFull,
                                                    Bitmap dshLightFull, Bitmap dshDarkFull) throws Exception {
        final class TileSpec {
            final String agent;
            final Bitmap src;
            final int cropY;
            final int cropH;
            TileSpec(String agent, Bitmap src, int cropY, int cropH) {
                this.agent = agent; this.src = src; this.cropY = cropY; this.cropH = cropH;
            }
        }
        List<TileSpec> specs = new ArrayList<>(30);
        int fullH = codexFull.getHeight();
        int[] yStarts = {0, 80, 180, 300, 460, 620, 780, 960, 0, 240};
        int[] cHeights = {fullH, fullH - 160, fullH - 280, fullH - 380, fullH - 520, fullH - 680, fullH - 840, fullH - 1020, 1600, 1900};
        for (int i = 0; i < 10; i++) {
            specs.add(new TileSpec("codex", codexFull, yStarts[i], Math.min(cHeights[i], fullH - yStarts[i])));
            specs.add(new TileSpec("antigravity", agFull, yStarts[i], Math.min(cHeights[i], fullH - yStarts[i])));
            Bitmap dshSrc = (i < 5) ? dshLightFull : dshDarkFull;
            specs.add(new TileSpec("dsh", dshSrc, yStarts[i], Math.min(cHeights[i], fullH - yStarts[i])));
        }
        Collections.shuffle(specs, new Random(20260422L));

        int cols = 6, rows = 5;
        int tileW = 280, tileH = 420, pad = 20, labelH = 34;
        int outW = cols * (tileW + pad) + pad;
        int outH = rows * (tileH + labelH + pad) + pad + 48;
        Bitmap panel = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(panel);
        c.drawColor(0xFF14161B);

        Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(0xFFE6EAF2);
        titlePaint.setTextSize(22f);
        c.drawText("BLIND STRUCTURAL RECOGNITION PANEL (30 Grayscale Tiles · Brand Marks & Text Masked)", pad, 34f, titlePaint);

        Paint grayPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        grayPaint.setColorFilter(new ColorMatrixColorFilter(cm));

        Paint tileLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tileLabelPaint.setColor(0xFFD0D6E2);
        tileLabelPaint.setTextSize(18f);
        Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2f);
        borderPaint.setColor(0xFF3E4658);

        JSONObject truth = new JSONObject();
        for (int i = 0; i < specs.size(); i++) {
            TileSpec ts = specs.get(i);
            String tileId = String.format(Locale.ROOT, "T%02d", i + 1);
            truth.put(tileId, ts.agent);

            int col = i % cols;
            int row = i / cols;
            int x = pad + col * (tileW + pad);
            int y = 48 + pad + row * (tileH + labelH + pad);

            c.drawText(tileId, x + 4, y + 22, tileLabelPaint);
            Rect srcR = new Rect(0, ts.cropY, ts.src.getWidth(), ts.cropY + ts.cropH);
            Rect dstR = new Rect(x, y + labelH, x + tileW, y + labelH + tileH);
            c.drawBitmap(ts.src, srcR, dstR, grayPaint);
            c.drawRect(dstR, borderPaint);
        }
        savePng(panel, "09-blind-decolored-panel.png");
        File gtFile = new File(PROOF_DIR, "blind_ground_truth.json");
        Files.write(gtFile.toPath(), truth.toString(2).getBytes(StandardCharsets.UTF_8));
    }

    // Neutralizes top-left brand icon & brand name text in header for strict blind structural evaluation.
    private static Bitmap maskBrandHeader(Bitmap src) {
        Bitmap copy = src.copy(Bitmap.Config.ARGB_8888, true);
        Canvas c = new Canvas(copy);
        Paint mask = new Paint();
        // Sample average luminance of top bar background so mask blends naturally in grayscale
        int bg = copy.getPixel(copy.getWidth() / 2, 16);
        mask.setColor(bg);
        // Cover brand icon + agent subtitle inside top bar only (leaves structural tabs/strips/rails intact!)
        c.drawRect(130, 12, 820, 146, mask);
        return copy;
    }

    private static Bitmap composeSideBySide(List<Bitmap> shots, List<String> labels) {
        int pad = 32, headerH = 64;
        int totalW = pad;
        int maxH = 0;
        for (Bitmap b : shots) {
            totalW += b.getWidth() + pad;
            if (b.getHeight() > maxH) maxH = b.getHeight();
        }
        // Scale down cleanly by 0.5x so multi-screen plates stay crisp & compact (~2000-2600px wide)
        float scale = 0.5f;
        int outW = Math.round(totalW * scale);
        int outH = Math.round((maxH + headerH + pad * 2) * scale);
        Bitmap out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawColor(0xFF0A0C10);
        c.scale(scale, scale);

        Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);
        textP.setColor(0xFFF2F4F8);
        textP.setTextSize(34f);
        Paint frameP = new Paint(Paint.ANTI_ALIAS_FLAG);
        frameP.setStyle(Paint.Style.STROKE);
        frameP.setStrokeWidth(3f);
        frameP.setColor(0xFF333B4E);

        int x = pad;
        for (int i = 0; i < shots.size(); i++) {
            Bitmap b = shots.get(i);
            c.drawText(labels.get(i), x, pad + 38f, textP);
            int y = pad + headerH;
            c.drawBitmap(b, x, y, null);
            c.drawRect(x, y, x + b.getWidth(), y + b.getHeight(), frameP);
            x += b.getWidth() + pad;
        }
        return out;
    }

    private static JSONObject[] findAgentTopic(Main a, String agentName) {
        for (JSONObject[] row : a.topics()) {
            if (agentName.equalsIgnoreCase(row[1].optString("agent"))) return row;
        }
        return null;
    }

    private static Rect boundsInRoot(ViewGroup root, View child) {
        Rect r = new Rect(0, 0, child.getWidth(), child.getHeight());
        root.offsetDescendantRectToMyCoords(child, r);
        return r;
    }
}
