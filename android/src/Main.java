package studio.prism.deck;

import android.app.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.text.style.*;
import android.text.format.DateUtils;
import android.net.Uri;
import android.util.TypedValue;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

import static studio.prism.deck.Sample.json;

// AliceIsWatching v2.2 Pure Native Android Activity (MASTER_BLUEPRINT_V21_NATIVE_ART.md).
// - Zero Bitmap/PNG marks (100% pure-Bezier Marks & IconGlyph), clean sans-serif-medium weight, zero decorative Unicode icons.
// - Zero-GC view reuse in ThreadRow (no removeAllViews on bind), NativeArt editorial & evidence-driven views.
// - Honest 3-axis transport/control/receipt states (zero connecting-state green leak).
// - Atomic DSH Light<->Dark workspace swap preserving draft & scroll anchor (0px drift).
public class Main extends Activity {
    static final int BG = Tokens.SHELL_BG;
    static final int CARD = Tokens.SHELL_SURFACE;
    static final int EDGE = Tokens.SHELL_BORDER;
    static final int INK = Tokens.SHELL_INK;
    static final int SUB = Tokens.SHELL_MUTED;
    static final int LIME = Tokens.SHELL_ACCENT;
    static final int SALMON = Tokens.SHELL_WARN;
    static final int VIOLET = Tokens.SHELL_INFO;
    static final int W = -1, H = -2;
    static final int REQ_CAMERA_PAIR = 2001;

    float density() { return getResources().getDisplayMetrics().density; }
    int dp(float i) { return Math.round(density() * i); }
    LinearLayout col() { LinearLayout a = new LinearLayout(this); a.setOrientation(LinearLayout.VERTICAL); return a; }
    LinearLayout row() { LinearLayout a = new LinearLayout(this); a.setGravity(Gravity.CENTER_VERTICAL); return a; }
    <T extends View> T pad(T a, int x, int y) { a.setPadding(dp(x), dp(y), dp(x), dp(y)); return a; }
    void gap(LinearLayout a, int y) { a.addView(new Space(this), W, dp(y)); }
    void space(LinearLayout a, int x) { a.addView(new Space(this), dp(x), 1); }
    void stretch(LinearLayout a, View b) { a.addView(b, new LinearLayout.LayoutParams(0, H, 1)); }
    void line(LinearLayout a) { View v = new View(this); v.setBackgroundColor(EDGE); a.addView(v, W, 1); }

    GradientDrawable shape(int color, int r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    // P0-05: Native sans-serif-medium weight (no synthetic bold smearing).
    TextView text(String t, int size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        v.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        v.setText(t);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(dp(3), 1);
        return v;
    }

    TextView trim(TextView t, int lines) {
        t.setMaxLines(lines);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    void action(View v, Runnable r, int color, int radius) {
        Drawable base = color == Color.TRANSPARENT ? null
                : SurfaceCraft.card(color, Color.TRANSPARENT, Color.TRANSPARENT, dp(radius));
        v.setBackground(SurfaceCraft.rippleSurface(base, 0x24ffffff, dp(radius)));
        v.setOnClickListener(w -> r.run());
        v.setFocusable(true);
    }

    TextView button(String name, boolean fill, Runnable r) {
        TextView b = pad(text(name, 15, fill ? Tokens.SHELL_ACCENT_INK : INK, true), 14, 11);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        Drawable surf = fill
                ? SurfaceCraft.card(LIME, Color.TRANSPARENT, Tokens.SHELL_RIM_HIGHLIGHT, dp(Tokens.RADIUS_MD))
                : SurfaceCraft.surfaceDrawable(SurfaceCraft.LEVEL_ELEVATED, Tokens.SHELL, density(), Tokens.RADIUS_MD, true);
        b.setBackground(SurfaceCraft.rippleSurface(surf, 0x24ffffff, dp(Tokens.RADIUS_MD)));
        b.setOnClickListener(w -> r.run());
        b.setFocusable(true);
        return b;
    }

    TextView pill(String s, int c, int bg) {
        TextView t = pad(text(s, 12, c, true), 10, 6);
        t.setBackground(SurfaceCraft.card(bg, Color.TRANSPARENT, Tokens.SHELL_RIM_HIGHLIGHT, dp(15)));
        t.setGravity(Gravity.CENTER);
        return t;
    }

    LinearLayout panel() {
        LinearLayout p = pad(col(), 17, 17);
        p.setBackground(SurfaceCraft.surfaceDrawable(SurfaceCraft.LEVEL_SURFACE, Tokens.SHELL, density(), Tokens.RADIUS_LG, false));
        return p;
    }

    LinearLayout heading(String s, String trailing) {
        LinearLayout l = row();
        stretch(l, text(s, 18, INK, true));
        if (!trailing.isEmpty()) l.addView(text(trailing, 13, SUB, false));
        return l;
    }

    void empty(LinearLayout p, String s) { p.addView(pad(text(s, 15, SUB, false), 0, 15), W, H); }

    EditText input(String hint) {
        EditText a = pad(new EditText(this), 15, 12);
        a.setSingleLine(true);
        a.setHint(hint);
        a.setHintTextColor(SUB);
        a.setTextColor(INK);
        a.setBackground(SurfaceCraft.focusableCard(Tokens.SHELL_ELEVATED, Tokens.SHELL_EDGE_STRONG,
                Tokens.SHELL_RIM_HIGHLIGHT, Tokens.SHELL_FOCUS_RING, dp(Tokens.RADIUS_MD), density()));
        a.setTextSize(15);
        a.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        return a;
    }

    View glyphButton(String glyphName, String desc, int color, Runnable tap) {
        FrameLayout box = new FrameLayout(this);
        box.addView(icon(glyphName, color), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        box.setMinimumWidth(dp(Tokens.TOUCH_MIN_DP));
        box.setMinimumHeight(dp(Tokens.TOUCH_MIN_DP));
        box.setContentDescription(desc);
        action(box, tap, Color.TRANSPARENT, 20);
        return box;
    }

    // Zero-GC pure-Bezier IconGlyph View (per-view Paint, immutable private Path).
    class Glyph extends View {
        String name;
        int color;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Glyph(String n, int c) { super(Main.this); name = n; color = c; }
        void setIcon(String n, int c) {
            this.name = n;
            this.color = c;
            paint.setAlpha(255);
            paint.setColorFilter(null);
            paint.setShader(null);
            invalidate();
        }
        @Override public void onDraw(Canvas canvas) {
            IconGlyph.draw(canvas, paint, name, color, getWidth(), getHeight());
        }
    }

    Glyph icon(String s, int color) { return new Glyph(s, color); }

    // Zero-GC pure-Bezier Brand Mark View (P0-01: zero Bitmap, zero white backing, optical centroid baked).
    class BrandMarkView extends View {
        private String markId;
        private boolean lightSurface;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BrandMarkView(String markId, boolean lightSurface) {
            super(Main.this);
            this.markId = Marks.canonical(markId);
            this.lightSurface = lightSurface;
        }
        void setMark(String markId, boolean lightSurface) {
            this.markId = Marks.canonical(markId);
            this.lightSurface = lightSurface;
            paint.setAlpha(255);
            paint.setColorFilter(null);
            paint.setShader(null);
            invalidate();
        }
        @Override public void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float side = Math.min(w, h);
            float l = (w - side) * 0.5f;
            float t = (h - side) * 0.5f;
            Marks.draw(canvas, paint, markId, l, t, side, lightSurface);
        }
    }

    BrandMarkView brandMark(String markId, boolean lightSurface) {
        return new BrandMarkView(markId, lightSurface);
    }

    static final class ThemeRestore {
        final String sessionId, draft, pageRev;
        final ArrayList<JSONObject> items;
        final long before;
        final boolean more, later, unseen;
        final Set<Long> opened;
        final int firstVisiblePos, topPx;
        ThemeRestore(String sessionId, String draft, String pageRev, ArrayList<JSONObject> items,
                     long before, boolean more, boolean later, boolean unseen, Set<Long> opened,
                     int firstVisiblePos, int topPx) {
            this.sessionId = sessionId; this.draft = draft; this.pageRev = pageRev;
            this.items = items; this.before = before; this.more = more; this.later = later;
            this.unseen = unseen; this.opened = opened;
            this.firstVisiblePos = firstVisiblePos; this.topPx = topPx;
        }
    }

    LinearLayout root, content;
    Link api;
    MachineVault vault;
    final FleetStore fleet = new FleetStore();
    final AttentionStore attention = new AttentionStore();
    Outbox outbox;
    StreamClient streams;

    Handler main = new Handler(Looper.getMainLooper());
    ExecutorService pool = Executors.newFixedThreadPool(3);
    ExecutorService controlPool = Executors.newFixedThreadPool(4);

    boolean visible, syncing, offline, dshDark;
    int themeVersion = 1;
    ThemeRestore pendingThemeRestore;
    int screen = 1, filter = 0, renderId = 0, epoch = 0, lastTab = 1;
    Reader reader;
    Map<String, Reader.Position> saved = new HashMap<>();
    LinkedHashMap<String, Reader.Cache> recent = new LinkedHashMap<>();
    Pocket pocket;
    final Library library = new Library();
    private JSONObject topicsHome;
    final ArrayList<JSONObject[]> sortedTopics = new ArrayList<>(), interactive = new ArrayList<>();
    private final Map<String, JSONObject[]> byIdentity = new HashMap<>();
    private final Runnable nextBatch = () -> { if (visible && library.loading()) refresh(); };
    final Relay relay = new Relay(this);
    final Discover discover = new Discover(this);
    final Shelf shelf = new Shelf(this);
    boolean fromThread = false;
    int inboxAt = -1, inboxOffset = 0;
    String project = "", selected = "", file = "", query = "";
    boolean diff = false, changedOnly = false;
    JSONObject home;
    Map<String, Integer> scrollY = new HashMap<>();
    ScrollView sc;
    String scrollKey = "";
    TextView badge, linkStatus;
    long lastSync, elapsed = -1;
    String lastIssue = "";
    private ConnectivityManager.NetworkCallback networkCallback;
    private BroadcastReceiver screenOffReceiver;
    private PairScanner activeScanner;

    // Atomic DSH Light<->Dark workspace swap: 0 draft loss, 0px scroll drift, synced system bars!
    void toggleDshDarkTheme() {
        dshDark = !dshDark;
        themeVersion++;
        if (screen == 4 && reader != null && reader.alive()) {
            String draft = reader.composer == null ? "" : reader.composer.getText().toString();
            int pos = reader.feed == null ? 0 : reader.feed.getFirstVisiblePosition();
            int topPx = reader.feed == null ? 0 : reader.top();
            pendingThemeRestore = new ThemeRestore(reader.id, draft, reader.pageRev,
                    new ArrayList<>(reader.items), reader.before, reader.more, reader.later,
                    reader.unseen, new HashSet<>(reader.opened), pos, topPx);
            reader.pausePump();
            render();
        }
    }

    void showHealth() {
        if (linkStatus == null || screen != 2) return;
        String msg = offline ? "连接中断 · " + lastIssue
                : lastSync > 0 ? "最近同步  " + new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(lastSync))
                + "   ·   " + elapsed + " ms"
                : "正在连接电脑…";
        linkStatus.setText(msg);
        Presence.applyTabularNums(linkStatus);
        linkStatus.setTextColor(offline ? SALMON : lastSync > 0 ? Tokens.SHELL_INFO : SUB);
    }

    final Runnable timer = new Runnable() {
        public void run() {
            if (visible) {
                if (!hasV2Fleet()) {
                    refresh();
                    main.postDelayed(this, screen == 4 ? 1300 : 3100);
                } else if (screen == 1) {
                    relay.update();
                    main.postDelayed(this, 1000);
                }
            }
        }
    };

    boolean hasV2Fleet() {
        return vault != null && !fleet.listMachines().isEmpty();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        api = new Link(this);
        vault = new MachineVault(this);
        vault.migrateLegacyV1IfNeeded();
        outbox = new Outbox(new Outbox.VaultStore(vault));
        pocket = Pocket.open(this);
        hydrateFleetFromVault();
        initStreamClient();
        registerSystemWatchers();

        root = col();
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets combined = ins.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(combined.left, combined.top, combined.right, combined.bottom);
            } else {
                v.setPadding(ins.getSystemWindowInsetLeft(), ins.getSystemWindowInsetTop(),
                        ins.getSystemWindowInsetRight(), ins.getSystemWindowInsetBottom());
            }
            return ins;
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        setContentView(root);
        home = demo() ? Sample.home() : json("projects", new JSONArray());
        render();
        handlePairIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handlePairIntent(intent);
    }

    private void handlePairIntent(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && "alicewatch".equals(data.getScheme()) && "pair".equals(data.getHost())) {
            pairWithV2Uri(data.toString(), false);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA_PAIR && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (activeScanner != null) activeScanner.dismiss();
            openQrScanner();
        }
    }

    private void hydrateFleetFromVault() {
        for (MachineVault.MachineRecord m : vault.listMachines()) {
            FleetStore.MachineRuntime rt = new FleetStore.MachineRuntime(m.machineId, m.alias, m.os, m.url);
            rt.vaultStatus = m.status;
            rt.rttMs = m.rttMs;
            rt.transportState = m.isRevoked() ? Presence.TransportState.FROZEN
                    : m.isActive() ? Presence.TransportState.DISCOVERED : Presence.TransportState.OFFLINE;
            fleet.upsertMachine(rt);
        }
    }

    private void initStreamClient() {
        streams = new StreamClient(new StreamClient.Callback() {
            @Override public void onConnected(String machineId, String scope, long rttMs) {
                fleet.setMachineTransport(machineId, Presence.TransportState.LIVE_CONNECTED, rttMs);
                vault.updateTelemetry(machineId, null, rttMs, System.currentTimeMillis());
                if ("summary".equals(scope)) fetchV2HomeSnapshot(machineId);
                main.post(() -> { if (!isDestroyed() && screen <= 2) render(); });
            }
            @Override public void onKeepalive(String machineId, String scope, long serverTimeMs) {
                vault.updateTelemetry(machineId, null, -1L, System.currentTimeMillis());
            }
            @Override public void onEvent(String machineId, String scope, String agent, String sessionId, StreamClient.SseFrame frame) {
                try {
                    JSONObject env = new JSONObject(frame.data);
                    vault.saveCursor(machineId, scope, agent, sessionId,
                            env.optString("epoch", "0"), env.optString("seq", "0"), env.optString("scopeSeq", "0"));
                    String type = env.optString("type", frame.event);
                    if ("focus".equals(scope)) {
                        main.post(() -> { if (reader != null && reader.alive()) reader.onV2FocusEvent(type, env); });
                        return;
                    }
                    if ("snapshot_required".equals(type)) {
                        fetchV2HomeSnapshot(machineId);
                    } else if ("approval".equals(type) || "session_upsert".equals(type) || "state".equals(type)) {
                        handleSummaryEvent(machineId, type, env);
                    }
                } catch (Exception ignored) {}
            }
            @Override public void onRevoked(String machineId) {
                main.post(() -> handleMachineRevoked(machineId));
            }
            @Override public void onDisconnected(String machineId, String scope, String errCode) {
                fleet.setMachineTransport(machineId, Presence.TransportState.OFFLINE, -1L);
                main.post(() -> { if (!isDestroyed() && screen <= 2) render(); });
            }
            @Override public String getLastEventId(String machineId, String scope, String agent, String sessionId) {
                MachineVault.CursorRecord c = vault.getCursor(machineId, scope, agent, sessionId);
                return c == null ? "" : c.lastEventId();
            }
            @Override public Signer.MonotonicClock getClock(String machineId) { return api.clockFor(machineId); }
            @Override public Signer.KeySigner getSigner(String machineId) { return api.signerFor(machineId); }
        });
    }

    private void registerSystemWatchers() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network network) {
                        if (streams != null) streams.onNetworkChanged();
                    }
                    @Override public void onLost(Network network) {
                        if (streams != null) streams.onNetworkChanged();
                    }
                };
                cm.registerDefaultNetworkCallback(networkCallback);
            }
        } catch (Throwable ignored) {}

        try {
            screenOffReceiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) && streams != null) {
                        streams.pauseAll();
                    }
                }
            };
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenOffReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenOffReceiver, f);
            }
        } catch (Throwable ignored) {}
    }

    @Override public void onResume() {
        super.onResume();
        visible = true;
        if (streams != null && hasV2Fleet()) {
            streams.resumeAll();
            for (MachineVault.MachineRecord m : vault.listMachines()) {
                if (m.isActive()) streams.startSummary(m);
            }
        }
        main.removeCallbacks(timer);
        timer.run();
    }

    @Override public void onPause() {
        if (screen == 4 && reader != null) {
            reader.pausePump();
            reader.save(false);
        }
        pocket.flush(null);
        visible = false;
        main.removeCallbacks(timer);
        super.onPause();
    }

    @Override protected void onStop() {
        if (streams != null) streams.pauseAll();
        super.onStop();
    }

    @Override public void onDestroy() {
        epoch++;
        if (activeScanner != null) {
            activeScanner.dismiss();
            activeScanner = null;
        }
        if (reader != null) {
            reader.pausePump();
            reader = null;
        }
        if (pocket != null) {
            pocket.detach();
        }
        if (streams != null) {
            streams.shutdown();
            streams = null;
        }
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Throwable ignored) {}
            networkCallback = null;
        }
        if (screenOffReceiver != null) {
            try { unregisterReceiver(screenOffReceiver); } catch (Throwable ignored) {}
            screenOffReceiver = null;
        }
        if (root != null) {
            root.setOnApplyWindowInsetsListener(null);
            root.removeAllViews();
        }
        inbox = null;
        listAdapter = null;
        sc = null;
        content = null;
        badge = null;
        linkStatus = null;
        emptyIllus = null;
        pendingThemeRestore = null;
        pool.shutdownNow();
        controlPool.shutdownNow();
        main.removeCallbacksAndMessages(null);
        if (vault != null) {
            vault.close();
            vault = null;
        }
        super.onDestroy();
    }

    boolean demo() { return api.base.isEmpty() && !hasV2Fleet(); }
    JSONArray projects() { return home.optJSONArray("projects"); }

    JSONObject proj() {
        if (screen == 4 && shelf.book != null) return shelf.project();
        JSONObject auto = library.project(project);
        if (auto != null) return auto;
        JSONArray a = projects();
        for (int i = 0; i < a.length(); i++) {
            JSONObject p = a.optJSONObject(i);
            if (project.equals(p.optString("key"))) return p;
        }
        return json("threads", new JSONArray());
    }

    JSONObject topic() {
        if (shelf.book == null) {
            JSONObject auto = library.thread(project, selected);
            if (auto != null) return auto;
        }
        JSONArray a = proj().optJSONArray("threads");
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.optJSONObject(i);
            if (selected.equals(t.optString("key"))) return t;
        }
        return new JSONObject();
    }

    String when(JSONObject t) {
        long date = t.optLong("stamp");
        if (date == 0) return "暂无更新";
        return DateUtils.getRelativeTimeSpanString(date, System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString();
    }

    void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

    static String error(Exception e) {
        if (e instanceof java.net.SocketTimeoutException) return "连接超时，请检查手机与电脑的 Tailscale";
        if (e instanceof IOException && e.getMessage() != null && e.getMessage().matches("(?s).*[\\u4e00-\\u9fff].*")) {
            return e.getMessage();
        }
        return "未能连接。检查 Tailscale、HTTPS 地址和电脑上的爱丽丝在看着你网关。";
    }

    void openQrScanner() {
        activeScanner = new PairScanner(this, rawUri -> pairWithV2Uri(rawUri, false));
        activeScanner.show();
    }

    void pairWithV2Uri(String rawUri, boolean explicitRetrust) {
        PairUri parsed;
        try {
            parsed = PairUri.parseAndVerify(rawUri);
        } catch (IOException e) {
            toast(e.getMessage());
            return;
        }
        final AlertDialog pending = new AlertDialog.Builder(this)
                .setTitle("正在完成 v2.0 双向配对…")
                .setMessage(parsed.alias + "  (#" + PairUri.shortFingerprint(parsed.machineId, fleet.allFingerprints()) + ")\n" + parsed.url)
                .setCancelable(false).show();

        controlPool.submit(() -> {
            try {
                JSONObject resp = api.pairV2(parsed);
                MachineVault.MachineRecord rec = vault.upsertPairedMachine(
                        resp.getString("machineId"),
                        parsed.url,
                        resp.optString("machinePubKey", parsed.pubKeyB64),
                        resp.optString("alias", parsed.alias),
                        resp.optString("os", parsed.os),
                        resp.optString("arch", ""),
                        resp.getString("deviceId"),
                        resp.optJSONObject("acl") != null ? resp.optJSONObject("acl").toString() : "{}",
                        resp.optString("epoch", "1"),
                        explicitRetrust);
                main.post(() -> {
                    pending.dismiss();
                    FleetStore.MachineRuntime rt = new FleetStore.MachineRuntime(rec.machineId, rec.alias, rec.os, rec.url);
                    rt.transportState = Presence.TransportState.LIVE_CONNECTED;
                    fleet.upsertMachine(rt);
                    if (streams != null) streams.startSummary(rec);
                    fetchV2HomeSnapshot(rec.machineId);
                    toast("配对成功：" + rec.alias);
                    nav(1);
                });
            } catch (Exception ex) {
                main.post(() -> {
                    pending.dismiss();
                    if (ex instanceof IOException && ex.getMessage() != null && ex.getMessage().contains("主机指纹已变化")) {
                        showRetrustDialog(rawUri, parsed);
                    } else {
                        toast(error(ex));
                    }
                });
            }
        });
    }

    private void showRetrustDialog(String rawUri, PairUri parsed) {
        String fpShort = PairUri.shortFingerprint(parsed.machineId, fleet.allFingerprints());
        new AlertDialog.Builder(this)
                .setTitle("主机指纹发生变化 — 需要重新信任")
                .setMessage("同一地址返回了不同的主机 Ed25519 指纹：\n\n"
                        + "主机：" + parsed.alias + " (" + Presence.osLabel(parsed.os) + ")\n"
                        + "新指纹：#" + fpShort + "\n"
                        + "地址：" + parsed.url + "\n\n"
                        + "旧连接已自动冻结，不会继承旧草稿或旧审批。仅在确认电脑重装/重初始化后继续。")
                .setNegativeButton("保持冻结", null)
                .setPositiveButton("确认重新信任", (d, w) -> pairWithV2Uri(rawUri, true))
                .show();
    }

    void handleMachineRevoked(String machineId) {
        vault.markRevoked(machineId);
        fleet.setMachineRevoked(machineId);
        fleet.setMachineTransport(machineId, Presence.TransportState.FROZEN, -1L);
        if (streams != null) streams.stopSummary(machineId);
        if (reader != null && reader.v2Mode && machineId.equals(reader.machineId) && streams != null) {
            streams.stopFocus();
        }
        FleetStore.MachineRuntime m = fleet.getMachine(machineId);
        toast("设备已被电脑端吊销（仅冻结 " + (m == null ? machineId.substring(0, 8) : m.alias) + "）");
        render();
    }

    void fetchV2HomeSnapshot(String machineId) {
        MachineVault.MachineRecord m = vault.getMachine(machineId);
        if (m == null || !m.isActive()) return;
        controlPool.submit(() -> {
            try {
                long t0 = SystemClock.elapsedRealtime();
                JSONObject snap = api.getHomeV2(m);
                long rtt = Math.max(0L, SystemClock.elapsedRealtime() - t0);
                JSONObject machineObj = snap.optJSONObject("machine");
                if (machineObj != null && !machineId.equals(machineObj.optString("machineId", machineId))) {
                    vault.flagFingerprintMismatch(machineId, machineObj.optString("machineId"));
                    main.post(() -> {
                        toast("检测到主机指纹变化，已冻结连接");
                        render();
                    });
                    return;
                }
                JSONObject wm = snap.optJSONObject("watermark");
                if (wm != null) {
                    vault.saveCursor(machineId, "summary", "", "",
                            wm.optString("epoch", "0"), wm.optString("seq", "0"), wm.optString("scopeSeq", "0"));
                }
                fleet.setMachineTransport(machineId, Presence.TransportState.LIVE_CONNECTED, rtt);
                vault.updateTelemetry(machineId, wm != null ? wm.optString("epoch") : null, rtt, System.currentTimeMillis());

                JSONArray sessArr = snap.optJSONArray("sessions");
                List<FleetStore.SessionEntry> entries = new ArrayList<>();
                if (sessArr != null) {
                    for (int i = 0; i < sessArr.length(); i++) {
                        JSONObject s = sessArr.optJSONObject(i);
                        if (s == null) continue;
                        FleetStore.SessionKey sk = new FleetStore.SessionKey(machineId, s.optString("agent"), s.optString("sessionId"));
                        List<String> caps = new ArrayList<>();
                        JSONArray ca = s.optJSONArray("capabilities");
                        if (ca != null) for (int k = 0; k < ca.length(); k++) caps.add(ca.optString(k));
                        entries.add(new FleetStore.SessionEntry(sk, s.optString("title"), s.optString("cwd"),
                                Presence.AgentControlState.from(s.optString("agentState")), caps,
                                s.optInt("unreadCount"), s.optInt("pendingApprovals"),
                                s.optBoolean("hasTaskBadge"), s.optString("hookState", "none"),
                                s.optLong("updatedAtMs"), s.optString("lastPreview")));
                    }
                }
                fleet.replaceSessionsForMachine(machineId, entries);

                long nowMono = SystemClock.elapsedRealtime();
                JSONArray appArr = snap.optJSONArray("approvals");
                List<AttentionStore.Item> attItems = new ArrayList<>();
                if (appArr != null) {
                    for (int i = 0; i < appArr.length(); i++) {
                        JSONObject ap = appArr.optJSONObject(i);
                        if (ap == null || !"pending".equals(ap.optString("status"))) continue;
                        AttentionStore.DedupKey dk = new AttentionStore.DedupKey(
                                machineId, ap.optString("agent"), ap.optString("sessionId"), ap.optString("approvalId"));
                        int urg = "high".equalsIgnoreCase(ap.optString("riskLevel"))
                                ? AttentionStore.URGENCY_APPROVAL_HIGH : AttentionStore.URGENCY_APPROVAL_NORMAL;
                        attItems.add(new AttentionStore.Item(dk, urg, "approval",
                                ap.optString("title"), ap.optString("commandPreview"), ap.optString("cwd"),
                                ap.optString("riskLevel"), ap.optString("turnId"), ap.optString("contentVersion"),
                                ap.optLong("expiresAtMs"), ap.optLong("serverRemainingMs"), nowMono, i, "pending"));
                    }
                }
                attention.replaceForMachine(machineId, attItems);
                rebuildV2HomeProjection();
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (screen == 1 && inbox != null) updateInbox();
                    else if (screen <= 2) render();
                });
            } catch (Exception ex) {
                if (ex instanceof Link.ApiError && ((Link.ApiError) ex).isRevoked()) {
                    main.post(() -> handleMachineRevoked(machineId));
                }
            }
        });
    }

    private void handleSummaryEvent(String machineId, String type, JSONObject env) {
        JSONObject p = env.optJSONObject("payload");
        if (p == null) return;
        if ("approval".equals(type)) {
            AttentionStore.DedupKey dk = new AttentionStore.DedupKey(
                    machineId, p.optString("agent", env.optString("agent")),
                    p.optString("sessionId", env.optString("sessionId")), p.optString("approvalId"));
            int urg = "high".equalsIgnoreCase(p.optString("riskLevel"))
                    ? AttentionStore.URGENCY_APPROVAL_HIGH : AttentionStore.URGENCY_APPROVAL_NORMAL;
            attention.upsert(new AttentionStore.Item(dk, urg, "approval",
                    p.optString("title"), p.optString("commandPreview"), p.optString("cwd"),
                    p.optString("riskLevel"), p.optString("turnId"), p.optString("contentVersion"),
                    p.optLong("expiresAtMs"), p.optLong("serverRemainingMs"), SystemClock.elapsedRealtime(),
                    parseLongSafe(env.optString("seq")), p.optString("status", "pending")));
            main.post(() -> { if (screen == 1) relay.update(); });
        } else if ("state".equals(type)) {
            List<String> caps = new ArrayList<>();
            JSONArray ca = p.optJSONArray("capabilities");
            if (ca != null) for (int i = 0; i < ca.length(); i++) caps.add(ca.optString(i));
            fleet.updateAgentCapabilities(machineId, p.optString("agent", env.optString("agent")),
                    Presence.AgentControlState.from(p.optString("agentState")), caps);
            main.post(() -> { if (reader != null && reader.alive()) reader.syncControls(); });
        } else if ("session_upsert".equals(type)) {
            fetchV2HomeSnapshot(machineId);
        }
    }

    private void rebuildV2HomeProjection() {
        JSONArray projectsArr = new JSONArray();
        for (FleetStore.MachineRuntime m : fleet.listMachines()) {
            JSONArray threads = new JSONArray();
            for (FleetStore.SessionEntry s : fleet.filteredSessions("", "")) {
                if (!m.machineId.equals(s.key.machineId)) continue;
                Presence.AgentKind kind = Presence.AgentKind.from(s.key.agent);
                threads.put(json("key", s.key.wireKey(), "identity", s.key.sessionId, "machineId", m.machineId,
                        "title", s.title, "hint", s.lastPreview, "agent", kind.displayName,
                        "agentState", s.agentState.wire, "hookState", s.hookState,
                        "stamp", s.updatedAtMs, "mode", s.canWrite() ? "resume" : "open",
                        "history", !s.canWrite(), "source", kind.displayName + " · " + m.alias));
            }
            projectsArr.put(json("key", "m:" + m.machineId, "name", m.alias, "threads", threads, "review", false));
        }
        home = json("projects", projectsArr, "continuity", true);
        topicsHome = null;
    }

    void submitV2ApprovalDecision(AttentionStore.Item item, String decision) {
        MachineVault.MachineRecord m = vault.getMachine(item.key.machineId);
        if (m == null || !m.isActive()) { toast("主机不可用"); return; }
        String cmdId = "apr_" + UUID.randomUUID().toString().replace("-", "");
        JSONObject body = json("commandId", cmdId, "decision", decision,
                "contentVersion", item.contentVersion, "turnId", item.turnId, "expiresAtMs", item.expiresAtMs);
        controlPool.submit(() -> {
            try {
                api.decideApprovalV2(m, item.key.eventId, body);
                attention.upsert(new AttentionStore.Item(item.key, item.urgency, item.kind, item.title,
                        item.commandPreview, item.cwd, item.riskLevel, item.turnId, item.contentVersion,
                        item.expiresAtMs, 0L, SystemClock.elapsedRealtime(), item.seq,
                        "approve".equals(decision) ? "approved" : "denied"));
                main.post(() -> {
                    toast("approve".equals(decision) ? "审批已提交（待回执 · 等待引擎执行）" : "已拒绝审批");
                    relay.update();
                });
            } catch (Exception ex) {
                main.post(() -> {
                    if (ex instanceof Link.ApiError) {
                        Link.ApiError ae = (Link.ApiError) ex;
                        if (ae.isRevoked()) { handleMachineRevoked(item.key.machineId); return; }
                        if ("already_decided".equals(ae.code)) {
                            toast("该审批已被另一台设备处理");
                            fetchV2HomeSnapshot(item.key.machineId);
                            return;
                        }
                    }
                    toast(error(ex));
                });
            }
        });
    }

    void reconcileV2Receipt(String machineId, String commandId) {
        MachineVault.MachineRecord m = vault.getMachine(machineId);
        if (m == null || !m.isActive()) { toast("主机不可用"); return; }
        controlPool.submit(() -> {
            try {
                JSONObject r = api.getReceiptV2(m, commandId);
                outbox.applyServerReceipt(commandId, r.optString("state"), r.optString("evidenceType"),
                        r.optString("turnId", ""), r.optString("sourceEventId", ""), r.optString("errorCode", ""));
                main.post(() -> {
                    toast("回执核对完成：" + Presence.ReceiptState.from(r.optString("state")).label);
                    if (reader != null && reader.alive()) reader.syncControls();
                    relay.update();
                });
            } catch (Exception ex) {
                main.post(() -> toast("未能取得回执，保持待核对（不自动重发）"));
            }
        });
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s); } catch (Exception e) { return 0L; }
    }

    interface Answer { void done(JSONObject o, String err); }

    void request(String path, JSONObject body, Answer cb) {
        final int ver = epoch;
        String base = api.base, tk = api.token, tag = path.equals("home") ? api.etag : "";
        String route = path.equals("home") ? library.path() : path;
        pool.submit(() -> {
            try {
                JSONObject obj = api.fetch(base, tk, route, body, tag);
                main.post(() -> { if (ver == epoch) cb.done(obj, null); });
            } catch (Exception ex) {
                main.post(() -> { if (ver == epoch) cb.done(ex instanceof Link.Declined ? json("declined", true) : null, error(ex)); });
            }
        });
    }

    void refresh() {
        if (syncing || pairing || demo() || hasV2Fleet()) return;
        syncing = true;
        long began = SystemClock.elapsedRealtime();
        request("home", null, (obj, err) -> {
            syncing = false;
            if (err != null) {
                boolean first = !offline;
                offline = true;
                lastIssue = err;
                showHealth();
                paintHeaderTransportBadge();
                if (screen == 4 && reader != null) reader.syncControls();
                if (inbox != null) { if (first) updateInbox(); else relay.update(); }
                if (first) toast(err);
                return;
            }
            elapsed = Math.max(0, SystemClock.elapsedRealtime() - began);
            lastSync = System.currentTimeMillis();
            received(obj);
            showHealth();
        });
    }

    // P0-07 Honest transport pill: ZERO green on transport/connecting!
    private void paintHeaderTransportBadge() {
        if (badge == null) return;
        String label;
        String iconName;
        int fg, bg;
        if (demo()) {
            label = "离线演示";
            iconName = "dashed_ring";
            fg = Tokens.SHELL_WARN;
            bg = Tokens.SHELL_WARN_BG;
        } else if (hasV2Fleet()) {
            int liveCount = 0;
            for (FleetStore.MachineRuntime m : fleet.listMachines()) {
                if (m.transportState == Presence.TransportState.LIVE_CONNECTED) liveCount++;
            }
            label = "舰队 " + liveCount + "/" + fleet.listMachines().size();
            iconName = liveCount > 0 ? "bridge_live" : "bridge_offline";
            fg = liveCount > 0 ? Tokens.SHELL_INFO : Tokens.SHELL_MUTED;
            bg = liveCount > 0 ? Tokens.SHELL_INFO_BG : Tokens.SHELL_ELEVATED;
        } else if (offline) {
            label = "连接中断";
            iconName = "bridge_offline";
            fg = Tokens.SHELL_WARN;
            bg = Tokens.SHELL_WARN_BG;
        } else if (lastSync == 0 && !home.has("library") && projects().length() == 0) {
            // Connecting / unconfirmed: neutral muted dashed ring (NEVER green!)
            label = "连接中";
            iconName = "dashed_ring";
            fg = Tokens.SHELL_MUTED;
            bg = Tokens.SHELL_ELEVATED;
        } else {
            // Confirmed transport: info blue bridge_live (NEVER green!)
            label = "已连接";
            iconName = "bridge_live";
            fg = Tokens.SHELL_INFO;
            bg = Tokens.SHELL_INFO_BG;
        }
        badge.setText(label);
        badge.setTextColor(fg);
        badge.setBackground(SurfaceCraft.card(bg, Color.TRANSPARENT, Tokens.SHELL_RIM_HIGHLIGHT, dp(15)));
        badge.setCompoundDrawablePadding(dp(5));
        badge.setCompoundDrawablesRelativeWithIntrinsicBounds(
                SurfaceCraft.iconDrawable(iconName, fg, dp(14)), null, null, null);
        Presence.applyTabularNums(badge);
    }

    void received(JSONObject obj) {
        boolean reconnect = offline;
        offline = false;
        paintHeaderTransportBadge();
        String prior = topic().optString("rev");
        boolean changed = obj != null && obj.has("projects");
        if (changed) {
            library.merge(obj);
            home = obj;
            api.etag = obj.optString("_tag");
            topicsHome = null;
            main.removeCallbacks(nextBatch);
            if (library.loading()) main.postDelayed(nextBatch, library.more() ? 40 : 650);
            if (screen == 3 && project.startsWith("g-") && library.project(project) == null) { nav(0); return; }
            if (reader != null && shelf.book == null && !reader.id.equals(topic().optString("identity", selected))) {
                reader.save(true);
                selected = project = "";
                nav(1);
                toast("记录来源已变化，请重新选择");
                return;
            }
        }
        topics();
        for (JSONObject[] row : interactive) {
            JSONObject t = row[1];
            String id = Relay.id(t);
            if (changed && !pocket.posting.contains(id)) pocket.updated(t);
            if (!pocket.outstanding(id)) continue;
            String nonce = pocket.get(id).optString("nonce");
            if (nonce.equals(Relay.work(t).optString("nonce"))) accepted(id, nonce);
            else if (!pocket.posting.contains(id)) reconcile(t, false);
        }
        if (screen == 1) {
            if (changed || reconnect || relay.only) updateInbox(); else relay.update();
        } else if ((screen == 0 || screen == 3) && changed) render();
        else if (screen == 8 && changed && !discover.hits.isEmpty()) render();
        else if (reader != null && shelf.book == null) {
            reader.syncControls();
            boolean newRev = !prior.equals(topic().optString("rev"));
            if (reader.retryBody) reader.recoverBody();
            else if (newRev && !reader.pageRev.equals(topic().optString("rev"))) reader.incoming();
        }
    }

    void checkAction(Reader r) {
        if (syncing || offline) { toast("正在等待最新状态"); return; }
        String proof = Pocket.operation(topic());
        syncing = true;
        api.etag = "";
        request("home", null, (fresh, err) -> {
            syncing = false;
            if (err != null || fresh == null) { toast("未取得最新状态，未重试操作"); return; }
            received(fresh);
            if (!r.alive() || !pocket.verifying(topic()) || !proof.equals(Pocket.operation(topic()))) return;
            new AlertDialog.Builder(this).setTitle("电脑仍在等待这项操作")
                    .setMessage("本次只核对了状态，没有重复提交。请确认电脑当前情况后，再重新选择操作。")
                    .setNegativeButton("继续等待", null)
                    .setPositiveButton("重新选择", (d, i) -> {
                        if (!r.alive() || !proof.equals(Pocket.operation(topic()))) return;
                        pocket.get(r.id).remove("control");
                        pocket.flush(null);
                        r.syncControls();
                    }).show();
        });
    }

    void accepted(String id, String nonce) {
        if (!pocket.confirm(id, nonce)) return;
        pocket.flush(null);
        if (reader != null && reader.id.equals(id)) {
            if (pocket.draft(id).isEmpty()) reader.composer.setText("");
            reader.syncControls();
        }
        if (inbox != null) updateInbox();
    }

    void reconcile(JSONObject t, boolean manual) {
        String id = Relay.id(t), nonce = pocket.get(id).optString("nonce");
        if (nonce.isEmpty() || demo() || offline || pocket.posting.contains(id) || pocket.checking.contains(id)) return;
        long now = System.currentTimeMillis();
        if (!manual && now - pocket.lastCheck.getOrDefault(id, 0L) < 12000) return;
        pocket.lastCheck.put(id, now);
        pocket.checking.add(id);
        request("receipt?key=" + Uri.encode(t.optString("key")) + "&identity=" + Uri.encode(id) + "&nonce=" + Uri.encode(nonce), null, (reply, err) -> {
            pocket.checking.remove(id);
            if (!nonce.equals(pocket.get(id).optString("nonce"))) return;
            if (err == null && reply.optBoolean("accepted") && id.equals(reply.optString("identity")) && nonce.equals(reply.optString("nonce"))) {
                accepted(id, nonce);
                if (manual) toast("电脑已收到，未重复发送");
                return;
            }
            if (!manual || reader == null || !reader.id.equals(id)) return;
            if (err != null) { toast(err); return; }
            String original = pocket.get(id).optString("pendingText");
            new AlertDialog.Builder(this).setTitle("网关未找到这次回执")
                    .setMessage("先查看原会话。不会自动重发。解除核对后保留草稿，若已另写新内容，可在「更多」找回上次原文。\n\n" + original)
                    .setNeutralButton("复制原文", (d, i) -> { if (reader != null && reader.id.equals(id)) reader.rich().copy(original); })
                    .setNegativeButton("继续等待", null)
                    .setPositiveButton("我已核对", (d, i) -> {
                        if (!nonce.equals(pocket.get(id).optString("nonce"))) return;
                        pocket.unconfirmed(id);
                        pocket.flush(null);
                        if (reader != null && reader.id.equals(id)) {
                            if (reader.composer.length() == 0) reader.composer.setText(pocket.draft(id));
                            reader.syncControls();
                        }
                    }).show();
        });
    }

    void nav(int target) {
        if (target != 4) shelf.book = null;
        if (target <= 2) lastTab = target;
        screen = target;
        render();
    }

    int parent = 0;

    @Override public void onBackPressed() {
        if (screen == 6) { nav(5); return; }
        if (screen == 4) {
            if (reader.commands != null && reader.commands.visible()) { reader.commands.close(); return; }
            if (reader.focus) { reader.focus(false); return; }
            reader.save(true);
            nav(parent);
            return;
        }
        if (screen == 5 && fromThread) { fromThread = false; nav(4); return; }
        if (screen == 5 || screen == 7) { nav(3); return; }
        if (screen == 3) { nav(0); return; }
        if (screen != 1) { nav(1); return; }
        super.onBackPressed();
    }

    String appVersionName() {
        try {
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            if (vn != null && !vn.trim().isEmpty()) return vn.trim();
        } catch (Throwable ignored) {}
        return Tokens.APP_VERSION;
    }

    void render() {
        if (sc != null) scrollY.put(scrollKey, sc.getScrollY());
        sc = null;
        renderId++;
        int id = renderId;
        root.removeAllViews();
        root.setBackgroundColor(BG);
        int flags = getWindow().getDecorView().getSystemUiVisibility();
        boolean light = screen == 4
                && Presence.AgentKind.from(topic().optString("agent")) == Presence.AgentKind.DSH
                && !dshDark;
        int bars = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(light ? flags | bars : flags & ~bars);
        int sysBarColor = light ? Tokens.DSH.bg : (screen == 4 ? Tokens.forAgent(topic().optString("agent"), dshDark).bg : BG);
        getWindow().setStatusBarColor(sysBarColor);
        getWindow().setNavigationBarColor(sysBarColor);
        badge = null;
        linkStatus = null;
        inbox = null;
        reader = null;
        if (screen == 4) { reader = new Reader(this); reader.show(); return; }
        if (screen < 3) {
            LinearLayout l = pad(row(), 18, 13);
            l.addView(brandMark("alice", false), dp(40), dp(40));
            space(l, 10);
            LinearLayout identity = col();
            identity.addView(trim(text("爱丽丝在看着你", 18, INK, true), 1));
            gap(identity, 2);
            TextView mark = text("AliceIsWatching v" + appVersionName(), 11, SUB, true);
            mark.setLetterSpacing(.04f);
            identity.addView(mark);
            stretch(l, identity);
            badge = pill("", SUB, Tokens.SHELL_ELEVATED);
            badge.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
            badge.setOnClickListener(v -> nav(2));
            paintHeaderTransportBadge();
            l.addView(badge);
            root.addView(l, W, H);
        } else {
            LinearLayout l = pad(row(), 9, 6);
            View back = glyphButton("back", "返回", INK, this::onBackPressed);
            l.addView(back);
            space(l, 5);
            String t = screen == 8 ? "搜索正文" : screen == 9 ? "离线阅读"
                    : screen == 3 ? proj().optString("name") : screen == 5 ? "文件与改动"
                    : screen == 6 ? file.substring(file.lastIndexOf('/') + 1) : "询问 Codex";
            stretch(l, trim(text(t, 19, INK, true), 1));
            if (screen == 6) {
                TextView mode = pill(diff ? "查看原文" : "查看差异", SALMON, Tokens.SHELL_WARN_BG);
                mode.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
                mode.setOnClickListener(v -> { diff = !diff; render(); });
                l.addView(mode);
            }
            space(l, 9);
            root.addView(l, W, H);
        }
        if (screen == 1) { all(); bottomTabs(); return; }
        sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setFillViewport(true);
        scrollKey = "" + screen + ":" + (screen >= 3 && screen < 8 ? project : "") + (screen == 6 ? file + diff : "");
        content = pad(col(), 20, 6);
        sc.addView(content, W, H);
        root.addView(sc, new LinearLayout.LayoutParams(W, 0, 1));
        switch (screen) {
            case 0: work(); break;
            case 2: connect(); break;
            case 3: projectPage(); break;
            case 5: files(); break;
            case 6: code(); break;
            case 7: review(); break;
            case 8: discover.show(); break;
            case 9: shelf.show(); break;
        }
        gap(content, 28);
        int y = scrollY.containsKey(scrollKey) ? scrollY.get(scrollKey) : 0;
        if (y != 0) sc.post(() -> { if (id == renderId) sc.scrollTo(0, y); });
        if (screen <= 2) bottomTabs();
    }

    // Bottom navigation with SurfaceCraft.activeTabPill indicator (P0-06)
    void bottomTabs() {
        line(root);
        LinearLayout tabs = pad(row(), 12, 6);
        String[] ns = {"项目", "会话", "舰队"};
        String[] icons = {"work", "chats", "fleet"};
        for (int i : new int[]{1, 0, 2}) {
            final int x = i;
            boolean active = i == screen;
            LinearLayout box = pad(col(), 0, 6);
            box.setGravity(Gravity.CENTER);
            box.setMinimumHeight(dp(Tokens.TOUCH_MIN_DP));
            int c = active ? LIME : SUB;
            FrameLayout pillWrap = new FrameLayout(this);
            pillWrap.setPadding(dp(16), dp(4), dp(16), dp(4));
            if (active) {
                pillWrap.setBackground(SurfaceCraft.activeTabPill(Tokens.SHELL_ELEVATED, Tokens.SHELL_RIM_HIGHLIGHT, dp(14)));
            }
            pillWrap.addView(icon(icons[i], c), new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            box.addView(pillWrap, H, H);
            gap(box, 3);
            TextView label = text(ns[i], 12, c, active);
            label.setGravity(Gravity.CENTER);
            box.addView(label, W, H);
            action(box, () -> nav(x), Color.TRANSPARENT, 16);
            stretch(tabs, box);
        }
        root.addView(tabs, W, H);
    }

    private void mountFleetSwitcherBar() {
        List<FleetStore.MachineRuntime> machines = fleet.listMachines();
        if (machines.isEmpty()) return;
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = pad(row(), 20, 4);
        String sel = fleet.selectedMachineFilter();
        long nowMono = SystemClock.elapsedRealtime();

        TextView allChip = pad(text("全部 (" + machines.size() + ")", 12, sel.isEmpty() ? Tokens.SHELL_ACCENT_INK : SUB, true), 12, 8);
        allChip.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        allChip.setGravity(Gravity.CENTER);
        Presence.applyTabularNums(allChip);
        action(allChip, () -> { fleet.setSelectedMachineFilter(""); updateInbox(); }, sel.isEmpty() ? LIME : CARD, 14);
        bar.addView(allChip);
        space(bar, 8);

        for (FleetStore.MachineRuntime m : machines) {
            boolean active = m.machineId.equals(sel);
            int pending = attention.pendingCountForMachine(m.machineId, nowMono);
            LinearLayout chip = pad(row(), 10, 6);
            chip.setMinimumHeight(dp(Tokens.TOUCH_MIN_DP));
            int fg = active ? Tokens.SHELL_ACCENT_INK : INK;
            chip.addView(icon(Presence.osIcon(m.os), fg), dp(16), dp(16));
            space(chip, 6);
            String rttStr = m.transportState == Presence.TransportState.LIVE_CONNECTED && m.rttMs >= 0
                    ? (" " + m.rttMs + "ms") : (" · " + m.transportState.label);
            TextView lbl = text(m.alias + rttStr + (pending > 0 ? " [" + pending + "]" : ""), 12, fg, true);
            Presence.applyTabularNums(lbl);
            chip.addView(lbl);
            action(chip, () -> { fleet.setSelectedMachineFilter(m.machineId); updateInbox(); }, active ? LIME : CARD, 14);
            bar.addView(chip);
            space(bar, 8);
        }
        hs.addView(bar, H, H);
        root.addView(hs, W, H);
    }

    ArrayList<JSONObject[]> topics() {
        if (topicsHome == home) return sortedTopics;
        topicsHome = home;
        sortedTopics.clear();
        interactive.clear();
        byIdentity.clear();
        for (int i = 0; i < projects().length(); i++) {
            JSONObject p = projects().optJSONObject(i);
            JSONArray a = p.optJSONArray("threads");
            for (int j = 0; j < a.length(); j++) {
                JSONObject[] row = {p, a.optJSONObject(j)};
                sortedTopics.add(row);
                byIdentity.put(Relay.id(row[1]), row);
                if (!row[1].optBoolean("history")) interactive.add(row);
            }
        }
        Collections.sort(sortedTopics, (a, b) -> Long.compare(b[1].optLong("stamp"), a[1].optLong("stamp")));
        return sortedTopics;
    }

    JSONObject[] indexed(String id) { topics(); return byIdentity.get(id); }

    void openChat(JSONObject p, JSONObject t) {
        if (t.optBoolean("invalid")) { toast("电脑上的记录已变化，请重新选择记录并启动网关"); return; }
        if (screen == 1 && inbox != null) {
            inboxAt = inbox.getFirstVisiblePosition();
            inboxOffset = inbox.getChildCount() == 0 ? 0 : inbox.getChildAt(0).getTop();
        }
        parent = screen;
        project = p.optString("key");
        selected = t.optString("key");
        fromThread = false;
        nav(4);
    }

    // Workbench screen featuring zero-GC NativeArt.HeroObservatoryView (P0-05)
    void work() {
        ArrayList<JSONObject[]> list = topics();
        LinearLayout head = row();
        stretch(head, text("工作台", 30, INK, true));
        TextView stats = text(projects().length() + " 个项目  /  " + list.size() + " 条会话", 13, SUB, false);
        Presence.applyTabularNums(stats);
        head.addView(stats);
        content.addView(head);
        gap(content, 17);

        LinearLayout heroCard = pad(row(), 18, 16);
        heroCard.setBackground(SurfaceCraft.surfaceDrawable(SurfaceCraft.LEVEL_SURFACE, Tokens.SHELL, density(), Tokens.RADIUS_XL, true));
        LinearLayout info = col();
        info.addView(text(list.isEmpty() ? "本地工作区" : "最近更新", 12, Tokens.SHELL_INFO, true));
        gap(info, 8);
        String n = list.isEmpty() ? "连接你的电脑" : list.get(0)[0].optString("name");
        info.addView(trim(text(n, 22, INK, true), 1));
        gap(info, 5);
        info.addView(text(list.isEmpty() ? "扫码配对多机舰队" : list.get(0)[1].optString("agent") + "   /   " + when(list.get(0)[1]), 13, SUB, false));
        gap(info, 16);
        LinearLayout ctaRow = row();
        ctaRow.addView(text(list.isEmpty() ? "扫码配对" : "继续阅读", 14, Tokens.SHELL_ACCENT, true));
        space(ctaRow, 4);
        ctaRow.addView(icon("chevron_right", Tokens.SHELL_ACCENT), dp(15), dp(15));
        info.addView(ctaRow, H, H);
        stretch(heroCard, info);
        space(heroCard, 10);
        NativeArt.HeroObservatoryView heroArt = new NativeArt.HeroObservatoryView(this);
        heroCard.addView(heroArt, dp(104), dp(104));
        heroCard.setOnClickListener(v -> { if (list.isEmpty()) nav(2); else openChat(list.get(0)[0], list.get(0)[1]); });
        content.addView(heroCard, W, H);
        gap(content, 25);

        content.addView(heading("我的项目", ""));
        gap(content, 12);
        if (projects().length() == 0) empty(content, offline ? "暂时离线，请检查连接" : "正在等待电脑同步…");
        for (int i = 0; i < Math.min(projectLimit, projects().length()); i++) {
            JSONObject p = projects().optJSONObject(i);
            JSONArray a = p.optJSONArray("threads");
            LinearLayout card = pad(row(), 15, 16);
            int accent = new int[]{SALMON, VIOLET, LIME}[i % 3];
            FrameLayout mark = new FrameLayout(this);
            mark.setBackground(SurfaceCraft.card((accent & 0xffffff) | 0x1c000000, Color.TRANSPARENT, Color.TRANSPARENT, dp(14)));
            mark.addView(icon("files", accent), new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
            card.addView(mark, dp(46), dp(46));
            space(card, 13);
            LinearLayout body = col();
            body.addView(trim(text(p.optString("name"), 17, INK, true), 1));
            gap(body, 7);
            LinkedHashSet<String> tags = new LinkedHashSet<>();
            for (int k = 0; k < a.length(); k++) tags.add(a.optJSONObject(k).optString("agent"));
            String detail = a.length() == 0 ? "文件与 Git" : TextUtils.join("  ·  ", tags);
            body.addView(trim(text(detail, 13, SUB, false), 1));
            stretch(card, body);
            space(card, 6);
            if ("running".equals(p.optString("status"))) card.addView(pill("分析中", Tokens.SHELL_INFO, Tokens.SHELL_INFO_BG));
            else {
                TextView cnt = text("" + a.length(), 15, SUB, false);
                Presence.applyTabularNums(cnt);
                card.addView(cnt);
            }
            space(card, 7);
            card.addView(icon("chevron_right", SUB), dp(18), dp(18));
            card.setBackground(SurfaceCraft.rippleSurface(
                    SurfaceCraft.surfaceDrawable(SurfaceCraft.LEVEL_SURFACE, Tokens.SHELL, density(), Tokens.RADIUS_LG, false),
                    0x24ffffff, dp(Tokens.RADIUS_LG)));
            card.setOnClickListener(v -> { project = p.optString("key"); showLimit = 30; nav(3); });
            content.addView(card, W, H);
            gap(content, 11);
        }
        if (projects().length() > projectLimit) content.addView(button("更多项目", false, () -> { projectLimit += 24; render(); }), W, H);
        if (demo()) {
            gap(content, 7);
            content.addView(button("扫码配对电脑", true, () -> nav(2)), W, H);
        }
    }

    void topicRow(JSONObject p, JSONObject t, boolean showProject) {
        Presence.AgentKind kind = Presence.AgentKind.from(t.optString("agent"));
        int c = kind == Presence.AgentKind.CODEX ? LIME : kind == Presence.AgentKind.DSH ? VIOLET : 0xffa8c5ff;
        LinearLayout l = panel(), top = row();
        top.addView(brandMark(kind.markId, false), dp(20), dp(20));
        space(top, 7);
        top.addView(text(t.optString("agent"), 13, c, true));
        space(top, 9);
        stretch(top, trim(text(showProject ? p.optString("name") : "", 12, SUB, false), 1));
        space(top, 5);
        top.addView(text(when(t), 12, SUB, false));
        l.addView(top);
        gap(l, 10);
        l.addView(trim(text(t.optString("title"), 16, INK, true), 2));
        if (!t.optString("title").equals(t.optString("hint"))) {
            gap(l, 6);
            l.addView(trim(text(t.optString("hint"), 14, SUB, false), 2));
        }
        l.setBackground(SurfaceCraft.rippleSurface(
                SurfaceCraft.surfaceDrawable(SurfaceCraft.LEVEL_SURFACE, Tokens.SHELL, density(), Tokens.RADIUS_LG, false),
                0x24ffffff, dp(Tokens.RADIUS_LG)));
        l.setOnClickListener(v -> openChat(p, t));
        content.addView(l, W, H);
        gap(content, 12);
    }

    String sessionSearch = "";
    String actionLabel(JSONObject t) { return relay.category(t); }

    // P0-05 Zero-GC ThreadRow: reuses a single BrandMarkView + unread Glyph without removeAllViews()!
    class ThreadRow extends LinearLayout {
        final BrandMarkView markView;
        final Glyph unreadDot;
        final TextView agent, stamp, title, hint, owner;

        ThreadRow() {
            super(Main.this);
            setOrientation(VERTICAL);
            setPadding(dp(20), 0, dp(20), 0);
            LinearLayout r = pad(row(), 0, 15);
            r.setGravity(Gravity.TOP);
            markView = brandMark("unknown", false);
            r.addView(markView, dp(38), dp(38));
            space(r, 12);
            LinearLayout info = col();
            LinearLayout a = row();
            agent = text("", 13, SUB, true);
            a.addView(agent);
            space(a, 7);
            owner = trim(text("", 12, SUB, false), 1);
            stretch(a, owner);
            space(a, 5);
            stamp = text("", 12, SUB, false);
            Presence.applyTabularNums(stamp);
            a.addView(stamp);
            info.addView(a);
            gap(info, 7);
            LinearLayout titleLine = row();
            unreadDot = icon("dot_unread", Tokens.SHELL_INFO);
            unreadDot.setVisibility(View.GONE);
            titleLine.addView(unreadDot, dp(10), dp(10));
            space(titleLine, 5);
            title = trim(text("", 17, INK, true), 1);
            stretch(titleLine, title);
            info.addView(titleLine, W, H);
            gap(info, 6);
            hint = trim(text("", 14, SUB, false), 2);
            hint.setLineSpacing(dp(4), 1);
            info.addView(hint);
            stretch(r, info);
            addView(r, W, H);
            line(this);
        }

        void bind(JSONObject p, JSONObject t) {
            Presence.AgentKind kind = Presence.AgentKind.from(t.optString("agent"));
            int c = kind == Presence.AgentKind.CODEX ? LIME : kind == Presence.AgentKind.DSH ? VIOLET : 0xffa8c5ff;
            markView.setMark(kind.markId, false);
            boolean hasUnread = relay.changed(t);
            unreadDot.setVisibility(hasUnread ? View.VISIBLE : View.GONE);
            if (hasUnread) unreadDot.setIcon("dot_unread", Tokens.SHELL_INFO);

            String label = actionLabel(t);
            if (relay.draft(t)) label += "  ·  草稿";
            agent.setText(t.optString("agent"));
            agent.setTextColor(c);
            owner.setText(" /  " + p.optString("name") + (t.has("ref") ? "   ·   " + t.optString("ref") : ""));
            stamp.setText(when(t));
            title.setText(t.optString("title"));
            String subtitle = t.optString("hint").replaceAll("[#*\u0060]", "").trim();
            if (subtitle.equals(t.optString("title"))) subtitle = t.optString("source", "最近更新");
            SpannableStringBuilder x = new SpannableStringBuilder(label + "   " + subtitle);
            x.setSpan(new ForegroundColorSpan(label.startsWith("待") || label.equals("需检查") ? SALMON : label.equals("只读") ? SUB : c),
                    0, label.length(), 33);
            hint.setText(x);
            action(this, () -> openChat(p, t), BG, 0);
        }
    }

    ListView inbox;
    BaseAdapter listAdapter;
    ArrayList<JSONObject[]> filtered = new ArrayList<>();
    TextView count, inboxHint, discoveryStatus;
    NativeArt.EmptyStateIllusView emptyIllus;

    void updateInbox() {
        if (inbox == null) return;
        filtered.clear();
        String needle = sessionSearch.toLowerCase(Locale.ROOT).trim();
        ArrayList<JSONObject[]> rows = topics();
        relay.update();
        if (relay.only) {
            rows = new ArrayList<>(interactive);
            Collections.sort(rows, (x, y) -> Integer.compare(relay.rank(x[1]), relay.rank(y[1])));
        }
        String machineFilter = fleet.selectedMachineFilter();
        for (JSONObject[] z : rows) {
            if (relay.only && relay.rank(z[1]) == 9) continue;
            JSONObject t = z[1];
            if (!machineFilter.isEmpty() && !machineFilter.equals(t.optString("machineId"))) continue;
            String provider = t.optString("agent");
            if (filter > 0 && !(filter == 1 ? "Codex" : filter == 2 ? "Antigravity" : "DSH").equals(provider)) continue;
            if (!needle.isEmpty() && !(provider + " " + z[0].optString("name") + " " + t.optString("title") + " " + t.optString("hint") + " " + t.optString("ref")).toLowerCase(Locale.ROOT).contains(needle)) continue;
            filtered.add(z);
        }
        if (emptyIllus != null) {
            emptyIllus.setKind(offline ? NativeArt.EmptyStateIllusView.Kind.OFFLINE_SLEEP
                    : NativeArt.EmptyStateIllusView.Kind.EMPTY_SESSIONS);
        }
        if (inboxHint != null) {
            inboxHint.setText(offline ? "暂时连不上电脑\n点这里打开离线收藏"
                    : !sessionSearch.isEmpty() || filter != 0 ? "没有匹配的会话，试试其他来源"
                    : library.loading() ? "正在读取电脑上的会话…" : "等待本机 Agent 产生会话\n有新消息时会自动显示");
        }
        String summary = library.status();
        discoveryStatus.setText(summary);
        discoveryStatus.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        count.setText(filtered.size() == topics().size() ? filtered.size() + " 条" : filtered.size() + " / " + topics().size());
        Presence.applyTabularNums(count);
        listAdapter.notifyDataSetChanged();
    }

    void all() {
        LinearLayout head = pad(row(), 20, 5);
        stretch(head, text("会话", 29, INK, true));
        count = text("", 14, SUB, false);
        Presence.applyTabularNums(count);
        head.addView(count);
        space(head, 8);
        TextView local = pad(text("离线", 14, LIME, true), 8, 12);
        local.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        local.setGravity(Gravity.CENTER);
        local.setOnClickListener(v -> nav(9));
        head.addView(local);
        space(head, 4);
        TextView search = pad(text(sessionSearch.isEmpty() ? "搜索" : "清空搜索", 14, SALMON, true), 6, 12);
        search.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        search.setGravity(Gravity.CENTER);
        head.addView(search);
        search.setOnClickListener(v -> {
            if (!sessionSearch.isEmpty()) { sessionSearch = ""; render(); return; }
            discover.choose();
        });
        root.addView(head, W, H);
        mountFleetSwitcherBar();
        LinearLayout tabs = pad(row(), 20, 9);
        int k = 0;
        for (String s : new String[]{"全部", "Codex", "Antigravity", "DSH"}) {
            int i = k++;
            TextView t = pad(text(s, 13, i == filter ? Tokens.SHELL_ACCENT_INK : SUB, true), 1, 10);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
            action(t, () -> { filter = i; relay.only = false; render(); }, i == filter ? LIME : CARD, 14);
            if (i != 0) space(tabs, 5);
            tabs.addView(t, new LinearLayout.LayoutParams(0, H, i == 2 ? 1.52f : i == 0 ? .72f : 1));
        }
        root.addView(tabs, W, H);
        discoveryStatus = pad(text("", 12, SUB, false), 20, 5);
        discoveryStatus.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("电脑自动发现")
                .setMessage(library.sources() + "\n\n当前电脑账户的会话会自动更新。点开会话时才加载正文。")
                .setPositiveButton("知道了", null).show());
        root.addView(discoveryStatus, W, H);
        relay.mount();
        FrameLayout container = new FrameLayout(this);
        inbox = new ListView(this);
        inbox.setDivider(null);
        inbox.setSelector(new ColorDrawable(0));
        inbox.setVerticalScrollBarEnabled(false);
        inbox.setClipToPadding(false);
        inbox.setPadding(0, 0, 0, dp(16));

        LinearLayout emptyWrap = pad(col(), 24, 30);
        emptyWrap.setGravity(Gravity.CENTER);
        emptyIllus = new NativeArt.EmptyStateIllusView(this, NativeArt.EmptyStateIllusView.Kind.EMPTY_SESSIONS);
        emptyWrap.addView(emptyIllus, dp(160), dp(110));
        gap(emptyWrap, 10);
        TextView zero = text("", 15, SUB, false);
        zero.setGravity(Gravity.CENTER);
        emptyWrap.addView(zero, W, H);
        emptyWrap.setOnClickListener(v -> { if (offline) nav(9); });
        inboxHint = zero;

        container.addView(emptyWrap, W, W);
        container.addView(inbox, W, W);
        inbox.setEmptyView(emptyWrap);
        listAdapter = new BaseAdapter() {
            public int getCount() { return filtered.size(); }
            public Object getItem(int i) { return filtered.get(i); }
            public long getItemId(int i) { return Relay.id(filtered.get(i)[1]).hashCode(); }
            public boolean hasStableIds() { return true; }
            public View getView(int i, View old, ViewGroup root) {
                ThreadRow view = old instanceof ThreadRow ? (ThreadRow) old : new ThreadRow();
                view.bind(filtered.get(i)[0], filtered.get(i)[1]);
                return view;
            }
        };
        inbox.setAdapter(listAdapter);
        updateInbox();
        root.addView(container, new LinearLayout.LayoutParams(W, 0, 1));
        if (inboxAt >= 0) { inbox.setSelectionFromTop(inboxAt, inboxOffset); inboxAt = -1; }
    }

    int showLimit = 30, projectLimit = 24;

    void goApp(String pkg, String fallback) {
        try {
            Intent in = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
            if (in == null && fallback != null && fallback.startsWith("https://")) {
                in = new Intent(Intent.ACTION_VIEW, Uri.parse(fallback));
            }
            if (in == null) { toast("请先安装对应的 Android 应用"); return; }
            startActivity(in);
        } catch (Exception ex) { toast("没有找到对应应用"); }
    }

    void original(boolean cd) {
        if (cd) goApp("com.openai.chatgpt", null);
        else goApp(null, "https://antigravity.google.com/");
    }

    void projectPage() {
        JSONObject p = proj();
        if (!p.optBoolean("history")) {
            LinearLayout actions = row();
            stretch(actions, button("文件与改动", true, () -> { query = ""; changedOnly = false; nav(5); }));
            space(actions, 10);
            stretch(actions, button("询问 Codex", false, () -> nav(7)));
            content.addView(actions);
        }
        if (p.optString("preview").startsWith("https://")) {
            gap(content, 10);
            TextView prevBtn = button("浏览器打开项目预览", false, () -> goApp(null, p.optString("preview")));
            prevBtn.setCompoundDrawablePadding(dp(6));
            prevBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    SurfaceCraft.iconDrawable("external_link", INK, dp(16)), null);
            content.addView(prevBtn, W, H);
        }
        if (!p.optString("status").isEmpty()) {
            gap(content, 16);
            LinearLayout result = panel();
            result.addView(text("Codex   /   " + (p.optString("status").equals("running") ? "正在分析" : "最近一次提问"), 13, Tokens.SHELL_INFO, true));
            gap(result, 10);
            result.addView(text(p.optString("question"), 16, INK, true));
            gap(result, 8);
            TextView a = text(p.optString("result"), 15, SUB, false);
            a.setTextIsSelectable(true);
            result.addView(a);
            content.addView(result);
        }
        gap(content, 23);
        content.addView(heading("会话记录", "按更新时间"));
        gap(content, 12);
        int shown = 0;
        for (JSONObject[] r : topics()) {
            if (project.equals(r[0].optString("key"))) {
                if (++shown > showLimit) break;
                topicRow(r[0], r[1], false);
            }
        }
        if (shown == 0) empty(content, "暂未发现会话。");
        if (shown > showLimit) content.addView(button("显示更多", false, () -> { showLimit += 30; render(); }));
    }

    void review() {
        JSONObject p = proj();
        gap(content, 6);
        content.addView(text(p.optString("name"), 22, INK, true));
        gap(content, 14);
        if (!p.optBoolean("review")) {
            empty(content, demo() ? "演示模式不会调用模型。配对电脑后可使用。" : "电脑未为本项目开启只读提问。");
            content.addView(button("返回项目", false, () -> nav(3)), W, H);
            return;
        }
        content.addView(text("新建一次独立的 Codex CLI 只读分析，使用电脑账号及额度，不续接已有对话。", 14, SUB, false));
        gap(content, 16);
        EditText a = input("想了解项目的哪一部分？");
        a.setSingleLine(false);
        a.setMinLines(5);
        a.setGravity(Gravity.TOP | Gravity.START);
        content.addView(a, W, H);
        gap(content, 14);
        int rid = renderId;
        TextView send = button("发送到电脑", true, () -> {});
        send.setOnClickListener(v -> {
            String prompt = a.getText().toString().trim();
            if (prompt.isEmpty()) { toast("请先填写问题"); return; }
            send.setEnabled(false);
            request("ask?key=" + project, json("text", prompt), (result, err) -> {
                if (rid != renderId) return;
                send.setEnabled(true);
                if (err != null) { toast(err); return; }
                toast("电脑已接收");
                nav(3);
                refresh();
            });
        });
        content.addView(send, W, H);
    }

    boolean pairing;

    void connect() {
        content.addView(text("舰队与配对", 28, INK, true));
        gap(content, 16);

        List<MachineVault.MachineRecord> machines = vault.listMachines();
        // Evidence-driven NetworkTopologyView when paired, or FirstRunPairIllusView on first run!
        LinearLayout visualCard = panel();
        if (machines.isEmpty()) {
            NativeArt.FirstRunPairIllusView illus = new NativeArt.FirstRunPairIllusView(this);
            visualCard.addView(illus, W, dp(140));
        } else {
            NativeArt.NetworkTopologyView topo = new NativeArt.NetworkTopologyView(this);
            List<NativeArt.NetworkTopologyView.Node> nodes = new ArrayList<>();
            for (MachineVault.MachineRecord m : machines) {
                FleetStore.MachineRuntime rt = fleet.getMachine(m.machineId);
                NativeArt.NetworkTopologyView.State st = m.isRevoked() || m.needsRetrust()
                        ? NativeArt.NetworkTopologyView.State.FROZEN
                        : (rt != null && rt.transportState == Presence.TransportState.LIVE_CONNECTED)
                        ? NativeArt.NetworkTopologyView.State.LIVE
                        : (rt != null && rt.transportState == Presence.TransportState.OFFLINE)
                        ? NativeArt.NetworkTopologyView.State.OFFLINE
                        : NativeArt.NetworkTopologyView.State.UNKNOWN;
                nodes.add(new NativeArt.NetworkTopologyView.Node(m.machineId, m.alias, m.os, st));
            }
            topo.setNodes(nodes);
            visualCard.addView(topo, W, dp(136));
        }
        content.addView(visualCard, W, H);
        gap(content, 14);

        LinearLayout p = panel();
        p.addView(text("添加电脑（配对协议 v2）", 18, INK, true));
        gap(p, 8);
        p.addView(text("使用离线 Camera2 + Ed25519 验签扫描桌面 60 秒一次性配对二维码，逐机绑定独立硬件密钥对，支持 Windows / macOS / Linux 多机共存。", 14, SUB, false));
        gap(p, 14);
        p.addView(button("扫描配对二维码（推荐）", true, this::openQrScanner), W, H);
        gap(p, 10);
        EditText manualUri = input("或粘贴 alicewatch://pair?v=2&...");
        p.addView(manualUri, W, H);
        gap(p, 10);
        p.addView(button("安全配对", false, () -> {
            String raw = manualUri.getText().toString().trim();
            if (raw.isEmpty()) { openQrScanner(); return; }
            pairWithV2Uri(raw, false);
        }), W, H);
        content.addView(p, W, H);

        if (!machines.isEmpty()) {
            gap(content, 20);
            content.addView(heading("已配对主机", machines.size() + " 台"), W, H);
            gap(content, 10);
            Collection<String> allFps = fleet.allFingerprints();
            for (MachineVault.MachineRecord m : machines) {
                FleetStore.MachineRuntime rt = fleet.getMachine(m.machineId);
                LinearLayout card = panel();
                LinearLayout top = row();
                top.addView(icon(Presence.osIcon(m.os), m.isActive() ? Tokens.SHELL_INFO : SALMON), dp(22), dp(22));
                space(top, 8);
                stretch(top, trim(text(m.alias, 17, INK, true), 1));
                String statusLabel = m.isRevoked() ? "已吊销" : m.needsRetrust() ? "指纹变更"
                        : rt != null ? rt.transportState.label : "已发现";
                int pillColor = m.isRevoked() ? Tokens.SHELL_DANGER : m.needsRetrust() ? Tokens.SHELL_WARN
                        : (rt != null && rt.transportState == Presence.TransportState.LIVE_CONNECTED ? Tokens.SHELL_INFO : SUB);
                top.addView(pill(statusLabel, pillColor, Tokens.SHELL_ELEVATED));
                card.addView(top, W, H);
                gap(card, 6);
                String fpShort = PairUri.shortFingerprint(m.machineId, allFps);
                String rttText = (rt != null && rt.rttMs >= 0) ? ("  ·  " + rt.rttMs + " ms") : "";
                TextView meta = text(Presence.osLabel(m.os) + "  ·  #" + fpShort + rttText + "\n" + m.url, 13, SUB, false);
                Presence.applyTabularNums(meta);
                card.addView(meta, W, H);
                gap(card, 12);
                LinearLayout btns = row();
                if (m.isActive()) {
                    stretch(btns, button("同步", false, () -> fetchV2HomeSnapshot(m.machineId)));
                    space(btns, 8);
                }
                stretch(btns, button("移除主机", false, () -> new AlertDialog.Builder(this)
                        .setTitle("移除主机 " + m.alias + "？")
                        .setMessage("仅清除此主机的本机密钥、草稿与游标，不影响舰队中其他主机。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("移除", (d, w) -> {
                            if (streams != null) streams.stopSummary(m.machineId);
                            vault.removeMachine(m.machineId);
                            fleet.removeMachine(m.machineId);
                            attention.removeMachine(m.machineId);
                            rebuildV2HomeProjection();
                            render();
                        }).show()));
                card.addView(btns, W, H);
                content.addView(card, W, H);
                gap(content, 10);
            }
        } else if (!api.base.isEmpty()) {
            gap(content, 16);
            LinearLayout legacyCard = panel();
            legacyCard.addView(text("旧版 v1 只读连接（请升级配对协议 v2）", 16, INK, true));
            gap(legacyCard, 7);
            legacyCard.addView(text(api.base, 14, SUB, false));
            gap(legacyCard, 12);
            linkStatus = text("", 14, Tokens.SHELL_INFO, false);
            showHealth();
            legacyCard.addView(linkStatus, W, H);
            gap(legacyCard, 12);
            legacyCard.addView(button("同一电脑重新配对 · 扫码升级", true, this::openQrScanner), W, H);
            content.addView(legacyCard, W, H);
        }

        gap(content, 24);
        content.addView(heading("原应用入口", ""));
        gap(content, 9);
        String[] names = {"ChatGPT  /  Codex", "Antigravity Web", "RustDesk 桌面", "DSH Go · 第三方客户端"};
        for (int i = 0; i < names.length; i++) {
            int n = i;
            LinearLayout l = pad(row(), 16, 17);
            l.setMinimumHeight(dp(Tokens.TOUCH_MIN_DP));
            stretch(l, text(names[i], 15, INK, true));
            l.addView(icon("external_link", SUB), dp(18), dp(18));
            action(l, () -> {
                if (n == 2) goApp("com.carriez.flutter_hbb", null);
                else if (n == 3) goApp("io.github.ccch1mneyyy.dsh_app", null);
                else original(n == 0);
            }, CARD, 14);
            content.addView(l, W, H);
            gap(content, 8);
        }
        empty(content, "需在原应用选择电脑和会话。\nAliceIsWatching v" + appVersionName() + "  /  Android");
    }

    private void files() {
        int id = renderId;
        LinearLayout top = row();
        EditText f = input("搜索路径或文件名");
        f.setText(query);
        f.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        stretch(top, f);
        space(top, 8);
        top.addView(button("搜索", true, () -> { query = f.getText().toString().trim(); sc.scrollTo(0, 0); render(); }));
        f.setOnEditorActionListener((v, i, e) -> { query = f.getText().toString().trim(); sc.scrollTo(0, 0); render(); return true; });
        content.addView(top);
        gap(content, 13);
        TextView summary = text("正在读取文件列表…", 13, SUB, false);
        LinearLayout status = row();
        stretch(status, summary);
        TextView toggle = pill(changedOnly ? "查看全部" : "仅改动", SALMON, Tokens.SHELL_WARN_BG);
        toggle.setMinHeight(dp(Tokens.TOUCH_MIN_DP));
        toggle.setOnClickListener(v -> { query = f.getText().toString().trim(); changedOnly = !changedOnly; render(); });
        status.addView(toggle);
        content.addView(status);
        gap(content, 10);
        LinearLayout body = col();
        content.addView(body, W, H);
        Answer cb = (obj, err) -> {
            if (id != renderId) return;
            if (err != null) { summary.setText("未载入"); empty(body, err); return; }
            JSONArray a = obj.optJSONArray("list");
            int count = obj.optInt("count");
            summary.setText(count > 240 ? "仅显示前 240 个匹配项" : "匹配 " + count + " 个  /  已跟踪 " + obj.optInt("total"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject item = a.optJSONObject(i);
                String name = item.optString("name"), statusCode = item.optString("code");
                if (changedOnly && statusCode.isEmpty()) continue;
                int idx = name.lastIndexOf('/');
                LinearLayout r = pad(row(), 4, 13), b = col();
                r.setMinimumHeight(dp(Tokens.TOUCH_MIN_DP));
                b.addView(trim(text(name.substring(idx + 1), 16, INK, true), 1));
                if (idx >= 0) { gap(b, 4); b.addView(trim(text(name.substring(0, idx), 13, SUB, false), 1)); }
                stretch(r, b);
                space(r, 6);
                if (!statusCode.isEmpty()) r.addView(pill(statusCode, SALMON, Tokens.SHELL_WARN_BG));
                space(r, 5);
                r.addView(icon("chevron_right", SUB), dp(18), dp(18));
                line(body);
                body.addView(r, W, H);
                action(r, () -> { file = name; diff = !statusCode.isEmpty(); nav(6); }, BG, 9);
            }
            if (body.getChildCount() == 0) empty(body, "没有符合条件的文件");
        };
        if (demo()) cb.done(Sample.files(query), null);
        else request("files?key=" + project + "&q=" + Uri.encode(query), null, cb);
    }

    void code() {
        int id = renderId;
        content.addView(text(file, 13, SUB, false));
        gap(content, 12);
        TextView body = pad(text("正在载入…", 14, INK, false), 12, 16);
        body.setTypeface(Typeface.MONOSPACE);
        Presence.applyTabularNums(body);
        body.setTextIsSelectable(true);
        body.setLineSpacing(dp(5), 1);
        body.setBackground(SurfaceCraft.card(CARD, EDGE, Tokens.SHELL_RIM_HIGHLIGHT, dp(Tokens.RADIUS_MD)));
        content.addView(body, W, H);
        Answer cb = (o, err) -> {
            if (id != renderId) return;
            if (err != null) { body.setText(err); return; }
            String s = o.optString("text");
            if (!diff) { body.setText(s.isEmpty() ? "空文件" : s); return; }
            SpannableStringBuilder out = new SpannableStringBuilder();
            for (String l : s.split("\n")) {
                int from = out.length();
                out.append(l).append("\n");
                int color = l.startsWith("+") ? Tokens.CODEX.diffAddText
                        : l.startsWith("-") ? Tokens.CODEX.diffDelText
                        : l.startsWith("@@") ? Tokens.CODEX.diffHunkText : INK;
                if (color != INK) out.setSpan(new ForegroundColorSpan(color), from, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            body.setText(out);
        };
        if (demo()) cb.done(json("text", Sample.file(file, diff)), null);
        else request("file?key=" + project + "&name=" + Uri.encode(file) + "&diff=" + (diff ? "1" : "0"), null, cb);
    }
}
