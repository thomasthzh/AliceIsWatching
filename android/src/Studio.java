package studio.prism.deck;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import android.text.*;
import android.text.style.*;
import java.util.regex.*;
import android.net.Uri;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;

// One Soul, Three Faces (MASTER_BLUEPRINT_V21_NATIVE_ART.md, P0-01..P0-08):
// - Explicit lowercase enum routing via Presence.AgentKind; unknown agent degrades to ReadOnlyStudio.
// - Zero raw Unicode decorative icons; canonical Marks & IconGlyph only; zero fake green states; zero hookAt fake-online inference.
// - Codex: vertical timelineRail + gutter-separated numbered Diff.
// - Antigravity: bespoke task_doc/plan_doc/walkthrough_doc icons + independent Hook pill.
// - DSH: header sun/moon atomic Light<->Dark toggle + 5-state ComposerCta mode selector.
abstract class Studio {
    final Reader r;
    final Main a;
    final Tokens.Palette palette;
    final int bg, ink, muted, panel, edge, bubble, accent;
    TextView model;
    boolean shelf;

    static Studio forSession(Reader r) {
        Presence.AgentKind kind = Presence.AgentKind.from(r.agent);
        switch (kind) {
            case CODEX: return new Codex(r);
            case ANTIGRAVITY: return new GravityApp(r);
            case DSH: return new Harness(r, r.a.dshDark);
            default: return new ReadOnlyStudio(r);
        }
    }

    Studio(Reader reader, Tokens.Palette palette) {
        this.r = reader;
        this.a = r.a;
        this.palette = palette;
        this.bg = palette.bg;
        this.ink = palette.ink;
        this.muted = palette.muted;
        this.panel = palette.surface;
        this.edge = palette.edge;
        this.bubble = palette.bubble;
        this.accent = palette.accent;
    }

    abstract void header();
    abstract void compose();
    abstract void activity(LinearLayout holder, JSONObject item, boolean expanded, Runnable toggle);
    void beforeResponse(LinearLayout holder, JSONObject item) {}
    void footer(LinearLayout holder) {}
    void refresh() {}
    int bodySize() { return 16; }
    String project() { return a.proj().optString("name"); }
    String topic() { return a.topic().optString("title"); }

    Drawable outline(int fill, int radiusDp) {
        return SurfaceCraft.card(fill, palette.edgeStrong, palette.rimHighlight, a.dp(radiusDp));
    }
    void rule(LinearLayout parent) {
        View line = new View(a);
        line.setBackgroundColor(edge);
        parent.addView(line, W, Math.max(1, a.dp(.65f)));
    }
    TextView link(String title, int color, Runnable tap) {
        TextView t = a.pad(a.text(title, 13, color, false), 10, 12);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        a.action(t, tap, Color.TRANSPARENT, 12);
        return t;
    }
    View icon(String name, String label, int color, Runnable tap) {
        FrameLayout box = new FrameLayout(a);
        box.addView(a.icon(name, color), new FrameLayout.LayoutParams(a.dp(20), a.dp(20), Gravity.CENTER));
        box.setMinimumWidth(a.dp(Tokens.TOUCH_MIN_DP));
        box.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
        box.setContentDescription(label);
        a.action(box, tap, Color.TRANSPARENT, 18);
        return box;
    }
    LinearLayout top() {
        LinearLayout row = a.pad(a.row(), 6, 4);
        row.addView(icon("back", "返回", ink, a::onBackPressed));
        a.space(row, 4);
        a.root.setBackgroundColor(bg);
        a.root.addView(row, W, H);
        return row;
    }
    void heading(LinearLayout bar, String title, String sub) {
        Presence.AgentKind kind = Presence.AgentKind.from(r.agent);
        Main.BrandMarkView badge = a.brandMark(kind.markId, palette.light);
        badge.setContentDescription(kind.displayName);
        bar.addView(badge, a.dp(26), a.dp(26));
        a.space(bar, 8);
        LinearLayout caption = a.col();
        caption.addView(a.trim(a.text(title, 16, ink, true), 1), W, H);
        if (!sub.isEmpty()) {
            a.gap(caption, 4);
            caption.addView(a.trim(a.text(sub, 12, muted, false), 1), W, H);
        }
        caption.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setContentDescription("切换同项目会话");
        a.action(caption, r::switcher, bg, 8);
        a.stretch(bar, caption);
    }
    void menu(LinearLayout bar) {
        r.focusButton = link("专注", muted, () -> r.focus(!r.focus));
        bar.addView(r.focusButton);
        bar.addView(icon("more", "会话工具", ink, r::tools));
    }
    void shelf() {
        shelf = !shelf;
        r.rail();
    }
    void files() {
        r.save(true);
        a.fromThread = true;
        a.query = "";
        a.changedOnly = false;
        a.nav(5);
    }
    void actions(LinearLayout card, JSONObject item, String time) {
        LinearLayout row = a.row();
        String body = item.optString("text");
        row.addView(icon("copy", item.optBoolean("long") ? "复制节选" : "复制全文", muted, () -> r.rich().copy(body)));
        if (!item.optBoolean("long") && a.proj().optJSONArray("threads").length() > 1) {
            row.addView(icon("share", "引用到其他会话", muted, () -> r.switcher(body)));
        }
        a.stretch(row, new Space(a));
        TextView tvTime = a.text(time, 12, muted, false);
        Presence.applyTabularNums(tvTime);
        row.addView(tvTime);
        card.addView(row, W, H);
    }
    void event(LinearLayout box, JSONObject m, boolean open, Runnable toggle, String glyph, String caption, int color) {
        LinearLayout line = a.pad(a.row(), 0, 4);
        line.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
        line.addView(a.icon(glyph, color), a.dp(17), a.dp(17));
        a.space(line, 9);
        a.stretch(line, a.text(caption, 14, muted, false));
        line.addView(a.icon(open ? "chevron_down" : "chevron_right", muted), a.dp(15), a.dp(15));
        a.action(line, toggle, Color.TRANSPARENT, 6);
        box.addView(line, W, H);
        if (open) {
            StringBuilder detailText = new StringBuilder();
            String src = m.optString("injectionSource", "");
            if (!src.isEmpty() && !"unknown".equals(src)) {
                detailText.append("来源: ").append(src);
            }
            if (m.has("exitCode") && !m.isNull("exitCode")) {
                if (detailText.length() > 0) detailText.append("  ·  ");
                detailText.append("退出码: ").append(m.optInt("exitCode"));
            }
            if (detailText.length() > 0) detailText.append("\n");
            detailText.append(m.optString("text"));
            TextView detail = a.pad(r.rich().label(detailText.toString(), 13, ink, false), 13, 8);
            detail.setBackground(SurfaceCraft.card(panel, edge, palette.rimHighlight, a.dp(Tokens.RADIUS_SM)));
            box.addView(detail, W, H);
        }
    }
    TextView slash() {
        TextView t = link("/", ink, () -> { if (r.commands != null) r.commands.toggle(); });
        t.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        t.setTextSize(18);
        t.setMinWidth(a.dp(Tokens.TOUCH_MIN_DP));
        t.setContentDescription("命令候选");
        return t;
    }
    LinearLayout inputBox(int radius) {
        r.dock = a.pad(a.col(), 12, 9);
        LinearLayout box = a.pad(a.col(), 9, 7);
        box.setBackground(SurfaceCraft.focusableCard(panel, palette.edgeStrong, palette.rimHighlight,
                palette.focusRing, a.dp(radius), a.density()));
        a.pad(r.composer, 7, 6);
        r.composer.setBackgroundColor(Color.TRANSPARENT);
        r.composer.setHintTextColor(muted);
        r.composer.setTextColor(ink);
        r.composer.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        box.addView(r.composer, W, H);
        r.dock.addView(box, W, H);
        a.root.addView(r.dock, W, H);
        LinearLayout controls = a.row();
        box.addView(controls, W, H);
        return controls;
    }
    void send(LinearLayout controls, int fill, int color) {
        TextView t = r.send;
        t.setTextColor(color);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        a.pad(t, 12, 4);
        t.setMinWidth(a.dp(Tokens.TOUCH_MIN_DP));
        t.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        a.action(t, r::sendPressed, fill, 24);
        controls.addView(t);
    }
    void context(LinearLayout controls) {
        model = a.trim(a.text("", 13, muted, false), 1);
        model.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        model.setGravity(Gravity.CENTER_VERTICAL);
        model.setOnClickListener(v -> r.capabilities());
        a.stretch(controls, model);
    }
    void update(String state, String label, String hint) {
        String history = a.topic().optString("model");
        String effort = a.topic().optString("effort");
        String mode = r.mode().equals("open") ? "只读"
                : r.mode().equals("queue") ? "等待下次调用"
                : a.topic().optString("scope").equals("workspace-write") ? "工作区写入" : "只读分析";
        String context = history.isEmpty() ? r.agent : history;
        if (!effort.isEmpty()) context += "  ·  " + effort;
        model.setText(context + "  ·  " + mode);
        model.setContentDescription("记录中的模型与当前权限：" + model.getText());
        r.send.setContentDescription(label);
        boolean isSend = "发送".equals(label);
        r.send.setTextSize(14);
        if (isSend) {
            r.send.setText("");
            r.send.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    SurfaceCraft.iconDrawable("arrow_up", r.send.getCurrentTextColor(), a.dp(20)), null, null, null);
        } else {
            r.send.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null);
            r.send.setText(label);
        }
        boolean important = !state.isEmpty() || a.offline;
        r.status.setVisibility(!r.focus && important ? View.VISIBLE : View.GONE);
        if (!a.offline && !state.equals("error") && !state.equals("approval")) r.status.setTextColor(muted);
        r.composer.setHint(hint);
        refresh();
    }
    Dialog sheet(String title, LinearLayout content) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout v = a.pad(a.col(), 19, 10);
        v.setBackground(SurfaceCraft.card(panel, edge, palette.rimHighlight, a.dp(Tokens.RADIUS_XL)));
        LinearLayout head = a.row();
        a.stretch(head, a.trim(a.text(title, 18, ink, true), 2));
        head.addView(link("完成", accent, d::dismiss));
        v.addView(head, W, H);
        a.gap(v, 6);
        rule(v);
        ScrollView sc = new ScrollView(a);
        sc.addView(content, W, H);
        v.addView(sc, new LinearLayout.LayoutParams(W, H));
        d.setContentView(v);
        Window w = d.getWindow();
        w.setGravity(Gravity.BOTTOM);
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        d.show();
        w.setLayout(W, H);
        return d;
    }
    void choice(LinearLayout group, String glyph, String title, String value, Runnable tap) {
        LinearLayout row = a.pad(a.row(), 5, 11);
        row.setMinimumHeight(a.dp(51));
        row.addView(a.icon(glyph, muted), a.dp(20), a.dp(20));
        a.space(row, 12);
        a.stretch(row, a.trim(a.text(title, 15, ink, false), 2));
        if (!value.isEmpty()) {
            TextView vt = a.text(value, 13, muted, false);
            Presence.applyTabularNums(vt);
            row.addView(vt);
            a.space(row, 6);
        }
        row.addView(a.icon("chevron_right", muted), a.dp(17), a.dp(17));
        a.action(row, tap, Color.TRANSPARENT, 9);
        group.addView(row, W, H);
    }
    void stats(LinearLayout parent, JSONObject o) {
        TextView plus = a.pad(a.text("+" + o.optInt("plus"), 13, palette.diffAddText, true), 5, 0);
        TextView minus = a.text("-" + o.optInt("minus"), 13, palette.diffDelText, true);
        Presence.applyTabularNums(plus);
        Presence.applyTabularNums(minus);
        parent.addView(plus);
        parent.addView(minus);
    }

    // --- Unknown agent strict read-only fallback (P0-01, P0-06) ---
    static final class ReadOnlyStudio extends Studio {
        ReadOnlyStudio(Reader r) { super(r, Tokens.UNKNOWN); }
        void header() {
            LinearLayout bar = top();
            heading(bar, topic(), project() + "   /   只读未知引擎");
            menu(bar);
            rule(a.root);
        }
        void activity(LinearLayout card, JSONObject item, boolean open, Runnable toggle) {
            event(card, item, open, toggle, "eye_readonly", item.optString("text"), muted);
        }
        void compose() {
            LinearLayout line = inputBox(16);
            context(line);
            r.composer.setEnabled(false);
            send(line, panel, muted);
            r.send.setEnabled(false);
        }
        void update(String state, String label, String hint) {
            super.update("readonly", "只读", "未知引擎已降级为只读模式");
            r.send.setEnabled(false);
        }
    }

    // --- Codex Carbon Editorial Dark Workspace (Timeline Rail + Gutter-Separated Diff) ---
    static final class Codex extends Studio {
        final CodexPicker picker = new CodexPicker(this);
        JSONObject snapshot;
        TextView summary;
        LinearLayout review;

        Codex(Reader r) { super(r, Tokens.CODEX); }

        void header() {
            LinearLayout bar = top();
            heading(bar, topic(), project() + "   /   Codex");
            if (!r.history()) bar.addView(icon("diff_badge", "审查更改", ink, this::changes));
            menu(bar);
            rule(a.root);
        }
        // Codex continuous 32dp left timeline rail + honest tool activity label
        void activity(LinearLayout card, JSONObject item, boolean open, Runnable toggle) {
            int n = item.optInt("count", 1);
            String caption = n > 1 ? "工具活动 · " + n + " 项操作" : item.optString("text");
            LinearLayout railRow = a.row();
            railRow.setGravity(Gravity.TOP);
            View rail = new View(a);
            rail.setBackground(SurfaceCraft.timelineRail(palette.edgeStrong, palette.accent, palette.surface,
                    a.density(), true, true));
            railRow.addView(rail, a.dp(32), open ? a.dp(92) : a.dp(Tokens.TOUCH_MIN_DP));
            a.space(railRow, 6);
            LinearLayout inner = a.col();
            event(inner, item, open, toggle, "terminal", caption, palette.accent);
            railRow.addView(inner, new LinearLayout.LayoutParams(0, H, 1f));
            card.addView(railRow, W, H);
        }
        // Codex asymmetric dual-capsule bar mounted above composer box (04-three-faces §1.3):
        // Left long params pill (independently scrollable) + 8dp gap + right compact approval pill (always reachable).
        // Bottom input row stays compact ([+] [/] [spacer] [Send]) so 320dp x 200% fontScale never clips Send CTA.
        void compose() {
            LinearLayout line = inputBox(21);

            LinearLayout capsuleBar = a.row();
            model = a.trim(a.text("", 13, muted, false), 1);
            model.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
            model.setGravity(Gravity.CENTER_VERTICAL);
            model.setPadding(a.dp(14), a.dp(6), a.dp(14), a.dp(6));
            model.setBackground(SurfaceCraft.card(palette.elevated, palette.edgeStrong, palette.rimHighlight, a.dp(24)));
            model.setOnClickListener(v -> picker.open("model"));
            HorizontalScrollView paramScroll = new HorizontalScrollView(a);
            paramScroll.setHorizontalScrollBarEnabled(false);
            paramScroll.setFillViewport(true);
            paramScroll.addView(model, H, H);
            capsuleBar.addView(paramScroll, new LinearLayout.LayoutParams(0, H, 1f));

            a.space(capsuleBar, 8);
            picker.grant = link("权限", ink, picker::permissions);
            picker.grant.setMaxLines(1);
            picker.grant.setEllipsize(TextUtils.TruncateAt.END);
            picker.grant.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
            picker.grant.setMinWidth(a.dp(Tokens.TOUCH_MIN_DP));
            picker.grant.setTextColor(ink);
            picker.grant.setBackground(SurfaceCraft.card(palette.bubble, palette.edgeStrong, palette.rimHighlight, a.dp(24)));
            capsuleBar.addView(picker.grant, H, H);

            LinearLayout.LayoutParams capLp = new LinearLayout.LayoutParams(W, H);
            capLp.bottomMargin = a.dp(6);
            r.dock.addView(capsuleBar, 0, capLp);

            line.addView(icon("plus", "项目与阅读工具", ink, this::options));
            a.space(line, 4);
            line.addView(slash());
            a.stretch(line, new Space(a));
            send(line, ink, bg);
        }
        void options() {
            LinearLayout v = a.col();
            Dialog d = sheet("当前项目", v);
            if (!r.history()) choice(v, "files", "文件与改动", "", () -> { d.dismiss(); files(); });
            if (!r.history()) choice(v, "diff_badge", "审查工作区", "", () -> { d.dismiss(); changes(); });
            choice(v, "book", "提问目录", "", () -> { d.dismiss(); r.outline(); });
            choice(v, "book", "阅读工具", "", () -> { d.dismiss(); shelf(); });
            if (picker.enabled()) {
                choice(v, "spark", "推理强度", CodexPicker.label(picker.effort), () -> { d.dismiss(); picker.open("effort"); });
                choice(v, "bolt", "单轮速度", CodexPicker.label(picker.speed), () -> { d.dismiss(); picker.open("speed"); });
            }
            choice(v, "shield", "会话权限", picker.policy(), () -> { d.dismiss(); picker.permissions(); });
            choice(v, "terminal", "线程状态", "", () -> { d.dismiss(); picker.status(); });
        }
        void footer(LinearLayout card) {
            if (r.history()) return;
            review = a.pad(a.col(), 13, 7);
            review.setBackground(outline(panel, 15));
            card.addView(review, W, H);
            refreshReview();
        }
        void refreshReview() {
            if (review == null) return;
            review.removeAllViews();
            LinearLayout head = a.row();
            head.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            summary = a.text("工作区更改", 14, ink, true);
            a.stretch(head, summary);
            if (snapshot != null) {
                JSONObject un = snapshot.optJSONObject("unstaged");
                summary.setText(un.optInt("count") + " 个未暂存文件");
                stats(head, un);
                a.space(head, 10);
            }
            head.addView(link("审查", ink, this::changes));
            review.addView(head, W, H);
            if (snapshot != null) {
                JSONArray list = snapshot.optJSONObject("unstaged").optJSONArray("files");
                for (int i = 0; i < Math.min(3, list.length()); i++) fileLine(review, list.optJSONObject(i), null);
            }
        }
        void fileLine(LinearLayout view, JSONObject o, Dialog d) {
            String name = o.optString("name");
            LinearLayout row = a.pad(a.row(), 0, 8);
            row.addView(a.icon("file", muted), a.dp(16), a.dp(16));
            a.space(row, 8);
            TextView nameView = a.trim(a.text(name, 13, ink, false), 1);
            nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            a.stretch(row, nameView);
            if (o.optBoolean("binary")) row.addView(a.text("二进制", 12, muted, false));
            else stats(row, o);
            row.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            a.action(row, () -> { if (d != null) d.dismiss(); file(name); }, Color.TRANSPARENT, 7);
            view.addView(row, W, H);
        }
        void load(boolean show) {
            Main.Answer cb = (o, e) -> {
                if (!r.alive()) return;
                if (e != null) { if (show) a.toast(e); return; }
                snapshot = o;
                refreshReview();
                if (!show) return;
                LinearLayout list = a.col();
                String branch = o.optString("branch");
                Dialog d = sheet("工作区更改" + (branch.isEmpty() ? "" : "  ·  " + branch), list);
                for (String kind : new String[]{"unstaged", "staged"}) {
                    JSONObject section = o.optJSONObject(kind);
                    JSONArray rows = section.optJSONArray("files");
                    LinearLayout title = a.pad(a.row(), 0, 14);
                    a.stretch(title, a.text((kind.equals("staged") ? "已暂存" : "未暂存") + "  " + section.optInt("count"), 15, ink, true));
                    stats(title, section);
                    list.addView(title, W, H);
                    if (rows.length() == 0) {
                        list.addView(a.pad(a.text("无变更（空 Diff）", 13, muted, false), 0, 6), W, H);
                    }
                    for (int i = 0; i < rows.length(); i++) fileLine(list, rows.optJSONObject(i), d);
                    if (section.optInt("count") > rows.length()) list.addView(a.text("仅列出前 200 项", 13, muted, false));
                    rule(list);
                }
                if (!r.history()) choice(list, "files", "浏览项目文件", "", () -> { d.dismiss(); files(); });
            };
            if (a.demo()) cb.done(Sample.changes(), null);
            else a.request("changes?key=" + a.project, null, cb);
        }
        void changes() { load(true); }

        // Dynamic numbered diff using WCAG AA palette (kept static for MobileTest compatibility)
        static SpannableStringBuilder numbered(String s) {
            return numbered(s, Tokens.CODEX);
        }
        static SpannableStringBuilder numbered(String s, Tokens.Palette p) {
            SpannableStringBuilder text = new SpannableStringBuilder();
            Pattern hunk = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
            int old = 0, next = 0;
            boolean inside = false;
            for (String row : s.split("\n")) {
                int pos = text.length(), color = p.ink, shade = 0;
                Matcher m = hunk.matcher(row);
                if (row.startsWith("diff --git ") || row.equals("工作区") || row.equals("已暂存")) inside = false;
                if (m.matches()) {
                    try {
                        old = Integer.parseInt(m.group(1));
                        next = Integer.parseInt(m.group(2));
                        inside = true;
                    } catch (NumberFormatException ex) { inside = false; }
                    color = p.diffHunkText;
                    shade = p.diffHunkBg;
                } else if (inside && (row.startsWith("+") || row.startsWith("-") || row.startsWith(" "))) {
                    boolean add = row.startsWith("+"), del = row.startsWith("-");
                    String left = add ? "" : String.valueOf(old++), right = del ? "" : String.valueOf(next++);
                    text.append(String.format(Locale.ROOT, "%3s %3s  ", left, right));
                    text.setSpan(new ForegroundColorSpan(p.muted), pos, text.length(), 33);
                    if (add) { color = p.diffAddText; shade = p.diffAddBg; }
                    if (del) { color = p.diffDelText; shade = p.diffDelBg; }
                } else if (row.startsWith("index ") || row.startsWith("+++ ") || row.startsWith("--- ") || row.startsWith("diff --git ")) {
                    continue;
                }
                int start = text.length();
                text.append(row).append("\n");
                text.setSpan(new ForegroundColorSpan(color), start, text.length(), 33);
                if (shade != 0) text.setSpan(new BackgroundColorSpan(shade), pos, text.length(), 33);
            }
            return text;
        }
        void file(String name) {
            Main.Answer cb = (o, err) -> {
                if (!r.alive()) return;
                if (err != null) { a.toast(err); return; }
                LinearLayout body = a.col();
                String raw = o.optString("text");
                if (raw.trim().isEmpty()) {
                    body.addView(a.pad(a.text("空 Diff（无内容变更）", 13, muted, false), 0, 12), W, H);
                } else {
                    // Gutter-separated non-selectable line numbers + selectable code column
                    SpannableStringBuilder gutterSb = new SpannableStringBuilder();
                    SpannableStringBuilder codeSb = new SpannableStringBuilder();
                    Pattern hunk = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
                    int old = 0, next = 0;
                    boolean inside = false;
                    for (String row : raw.split("\n")) {
                        Matcher m = hunk.matcher(row);
                        if (row.startsWith("diff --git ") || row.equals("工作区") || row.equals("已暂存")) inside = false;
                        if (row.startsWith("index ") || row.startsWith("+++ ") || row.startsWith("--- ") || row.startsWith("diff --git ")) continue;
                        int cs = codeSb.length(), fg = palette.ink, bgShade = 0;
                        if (m.matches()) {
                            try { old = Integer.parseInt(m.group(1)); next = Integer.parseInt(m.group(2)); inside = true; }
                            catch (NumberFormatException ex) { inside = false; }
                            gutterSb.append("       \n");
                            fg = palette.diffHunkText;
                            bgShade = palette.diffHunkBg;
                        } else if (inside && (row.startsWith("+") || row.startsWith("-") || row.startsWith(" "))) {
                            boolean add = row.startsWith("+"), del = row.startsWith("-");
                            gutterSb.append(String.format(Locale.ROOT, "%3s %3s\n", add ? "" : String.valueOf(old++), del ? "" : String.valueOf(next++)));
                            if (add) { fg = palette.diffAddText; bgShade = palette.diffAddBg; }
                            if (del) { fg = palette.diffDelText; bgShade = palette.diffDelBg; }
                        } else {
                            gutterSb.append("       \n");
                        }
                        codeSb.append(row).append("\n");
                        codeSb.setSpan(new ForegroundColorSpan(fg), cs, codeSb.length(), 33);
                        if (bgShade != 0) codeSb.setSpan(new BackgroundColorSpan(bgShade), cs, codeSb.length(), 33);
                    }
                    LinearLayout split = a.row();
                    split.setGravity(Gravity.TOP);
                    TextView gutter = a.pad(a.text("", 13, muted, false), 6, 12);
                    gutter.setTypeface(Typeface.MONOSPACE);
                    Presence.applyTabularNums(gutter);
                    gutter.setTextIsSelectable(false);
                    gutter.setText(gutterSb);
                    gutter.setLineSpacing(a.dp(7), 1f);
                    split.addView(gutter, H, H);

                    TextView code = a.pad(a.text("", 13, ink, false), 6, 12);
                    code.setTypeface(Typeface.MONOSPACE);
                    Presence.applyTabularNums(code);
                    code.setTextIsSelectable(true);
                    code.setText(codeSb);
                    code.setLineSpacing(a.dp(7), 1f);
                    HorizontalScrollView wide = new HorizontalScrollView(a);
                    wide.addView(code, H, H);
                    split.addView(wide, new LinearLayout.LayoutParams(0, H, 1f));
                    body.addView(split, W, H);
                }
                body.addView(link("复制补丁", ink, () -> r.rich().copy(raw)));
                sheet(name, body);
            };
            if (a.demo()) cb.done(Sample.json("text", Sample.file(name, true)), null);
            else a.request("file?key=" + a.project + "&name=" + Uri.encode(name) + "&diff=1", null, cb);
        }
        void update(String state, String label, String hint) {
            super.update(state, label, r.mode().equals("open") ? "起草后转到 Codex" : "发消息，输入 / 命令或 @ 引用文件");
            picker.paint();
            if (state.equals("approval") && !a.offline) {
                r.status.setText((a.demo() ? "演示 · " : "") + "请求权限  " + Relay.left(r.work()) + "  ·  点此查看命令");
                r.status.setOnClickListener(v -> r.sendPressed());
            }
        }
    }

    // --- Antigravity Precision Slate-Blue Workspace ---
    // P0-06 & P0-07: Bespoke task_doc/plan_doc/walkthrough_doc icons + independent Hook pill (NO hookAt fake-online inference!).
    static final class GravityApp extends Studio {
        TextView hookBadge;
        GravityApp(Reader r) { super(r, Tokens.ANTIGRAVITY); }

        static String artifactIcon(String name) {
            if ("task.md".equals(name)) return "task_doc";
            if (name != null && name.startsWith("implementation")) return "plan_doc";
            if (name != null && name.startsWith("walkthrough")) return "walkthrough_doc";
            return "file";
        }

        void header() {
            LinearLayout bar = top();
            heading(bar, topic(), project() + "   /   " + a.topic().optString("source", "Antigravity"));
            bar.addView(icon("split", "总览", ink, this::overview));
            menu(bar);
            // Independent horizontal chip strip (radius 6dp, square status indicator, no shared outer box)
            HorizontalScrollView chipScroll = new HorizontalScrollView(a);
            chipScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout strip = a.pad(a.row(), 16, 4);
            hookBadge = a.pad(a.text("", 12, palette.info, true), 10, 6);
            hookBadge.setMinHeight(a.dp(36));
            hookBadge.setGravity(Gravity.CENTER_VERTICAL);
            hookBadge.setBackground(SurfaceCraft.card(panel, palette.edgeStrong, palette.rimHighlight, a.dp(6)));
            hookBadge.setCompoundDrawablePadding(a.dp(5));
            hookBadge.setOnClickListener(v -> r.capabilities());
            strip.addView(hookBadge);
            a.space(strip, 6);
            if (has("task.md")) {
                TextView taskChip = a.pad(a.text("任务进度", 12, ink, true), 10, 6);
                taskChip.setMinHeight(a.dp(36));
                taskChip.setGravity(Gravity.CENTER_VERTICAL);
                taskChip.setBackground(SurfaceCraft.card(bubble, palette.edgeStrong, palette.rimHighlight, a.dp(6)));
                taskChip.setCompoundDrawablePadding(a.dp(4));
                taskChip.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        SurfaceCraft.iconDrawable("task_doc", accent, a.dp(14)), null,
                        SurfaceCraft.iconDrawable("chevron_down", muted, a.dp(13)), null);
                taskChip.setOnClickListener(v -> tasks());
                strip.addView(taskChip);
            }
            chipScroll.addView(strip, H, H);
            a.root.addView(chipScroll, W, H);
            rule(a.root);
        }
        // Discrete Spark step row (no vertical rail — unmistakable vs Codex timeline)
        void activity(LinearLayout card, JSONObject m, boolean open, Runnable toggle) {
            LinearLayout wrap = a.pad(a.col(), 0, 6);
            event(wrap, m, open, toggle, "spark", m.optInt("count", 1) + " 个执行步骤", accent);
            card.addView(wrap, W, H);
        }
        void compose() {
            LinearLayout controls = inputBox(16);
            controls.addView(icon("plus", "项目总览", ink, this::overview));
            controls.addView(slash());
            a.space(controls, 3);
            context(controls);
            model.setOnClickListener(v -> { if (has("task.md")) tasks(); else overview(); });
            controls.addView(icon("book", "阅读工具", muted, this::shelf));
            a.space(controls, 4);
            send(controls, accent, bg);
        }
        void update(String state, String label, String hint) {
            super.update(state, label, r.mode().equals("queue") ? "补充要求，@ 引用成果" : "起草后转到 Antigravity");
            // P0-07: Strict explicit hookState only — NEVER infer online from historical hookAt!
            String hs = a.topic().optString("hookState", "pending");
            if (hookBadge != null) {
                boolean connected = "connected".equals(hs);
                boolean errored = "error".equals(hs);
                int col = connected ? palette.info : errored ? palette.danger : palette.warn;
                hookBadge.setText(connected ? "Hook 已连接" : errored ? "Hook 异常" : "Hook 待接入");
                hookBadge.setTextColor(col);
                hookBadge.setCompoundDrawablesRelativeWithIntrinsicBounds(
                        SurfaceCraft.iconDrawable("hook", col, a.dp(14)), null, null, null);
            }
            if (has("task.md")) {
                model.setText("任务进度");
                model.setCompoundDrawablePadding(a.dp(4));
                model.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                        SurfaceCraft.iconDrawable("chevron_down", muted, a.dp(14)), null);
                model.setContentDescription("按状态查看任务清单");
            } else if (r.mode().equals("queue") && !"connected".equals(hs) && !a.demo() && state.isEmpty()) {
                model.setText("Antigravity  ·  等待 Hook 接入");
                model.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null);
            }
        }
        void footer(LinearLayout holder) {
            r.docs = a.col();
            holder.addView(r.docs, W, H);
            refresh();
        }
        // Antigravity Three-Sheet Stepped Artifact Stack (back sheets inset 8dp & peeking 8dp above, 3 folder tabs)
        void refresh() {
            if (r.docs == null) return;
            JSONArray docs = a.topic().optJSONArray("artifacts");
            String sig = docs == null ? "" : docs.toString();
            if (sig.equals(r.docs.getTag())) return;
            r.docs.removeAllViews();
            r.docs.setTag(sig);
            if (docs == null || docs.length() == 0) return;

            LinearLayout stack = a.col();
            // Back sheet #2 peeking top (16dp horizontal inset)
            if (docs.length() >= 3) {
                View back2 = new View(a);
                back2.setBackground(SurfaceCraft.card(palette.bg, palette.edgeStrong, palette.rimHighlight, a.dp(8)));
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(W, a.dp(8));
                lp2.leftMargin = a.dp(16); lp2.rightMargin = a.dp(16);
                stack.addView(back2, lp2);
            }
            // Back sheet #1 peeking top (8dp horizontal inset)
            if (docs.length() >= 2) {
                View back1 = new View(a);
                back1.setBackground(SurfaceCraft.card(palette.elevated, palette.edgeStrong, palette.rimHighlight, a.dp(10)));
                LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(W, a.dp(8));
                lp1.leftMargin = a.dp(8); lp1.rightMargin = a.dp(8);
                stack.addView(back1, lp1);
            }
            // Three folder tabs (left / center / right)
            LinearLayout tabRow = a.row();
            for (int k = 0; k < Math.min(3, docs.length()); k++) {
                String name = docs.optString(k);
                LinearLayout tab = a.pad(a.row(), 8, 6);
                tab.setGravity(Gravity.CENTER);
                tab.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
                tab.setBackground(SurfaceCraft.card(k == 0 ? panel : palette.elevated, palette.edgeStrong, palette.rimHighlight, a.dp(8)));
                tab.addView(a.icon(artifactIcon(name), accent), a.dp(15), a.dp(15));
                a.space(tab, 5);
                tab.addView(a.trim(a.text(r.artifactName(name), 12, k == 0 ? ink : muted, k == 0), 1));
                tab.setOnClickListener(v -> r.artifact(name));
                tabRow.addView(tab, new LinearLayout.LayoutParams(0, H, 1f));
                if (k < Math.min(3, docs.length()) - 1) a.space(tabRow, 4);
            }
            stack.addView(tabRow, W, H);

            // Front sheet body showing primary artifact card
            String frontName = docs.optString(0);
            LinearLayout frontCard = a.pad(a.row(), 13, 12);
            frontCard.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            frontCard.setBackground(outline(panel, 12));
            frontCard.addView(a.icon(artifactIcon(frontName), accent), a.dp(20), a.dp(20));
            a.space(frontCard, 10);
            LinearLayout text = a.col();
            text.addView(a.text(r.artifactName(frontName), 15, ink, true));
            a.gap(text, 3);
            text.addView(a.trim(a.text(frontName + "  ·  共 " + docs.length() + " 份成果", 12, muted, false), 1));
            a.stretch(frontCard, text);
            frontCard.addView(a.icon("chevron_right", muted), a.dp(16), a.dp(16));
            frontCard.setOnClickListener(v -> r.artifact(frontName));
            stack.addView(frontCard, W, H);

            r.docs.addView(stack, W, H);
            a.gap(r.docs, 8);
        }
        boolean has(String name) {
            JSONArray docs = a.topic().optJSONArray("artifacts");
            for (int i = 0; docs != null && i < docs.length(); i++) {
                if (name.equals(docs.optString(i))) return true;
            }
            return false;
        }
        void tasks() {
            if (!has("task.md")) { a.toast("未开放任务清单"); return; }
            Main.Answer cb = (obj, error) -> {
                if (!r.alive()) return;
                if (error != null) { a.toast(error); return; }
                LinearLayout box = a.col();
                Dialog d = sheet("Antigravity · 任务进度", box);
                String text = obj.optString("text");
                String[] lines = text.split("\n");
                ArrayList<String> tasks = new ArrayList<>();
                ArrayList<Integer> states = new ArrayList<>();
                Pattern item = Pattern.compile("^\\s*[-*+]\\s+\\[([xX/ ])\\]\\s+(.+)$");
                int done = 0;
                boolean fence = false;
                for (String line : lines) {
                    if (line.trim().startsWith("```") || line.trim().startsWith("~~~")) { fence = !fence; continue; }
                    Matcher m = item.matcher(line);
                    if (fence || !m.matches()) continue;
                    int state = m.group(1).equals("/") ? 1 : m.group(1).equals(" ") ? 0 : 2;
                    if (state == 2) done++;
                    states.add(state);
                    tasks.add(m.group(2).trim());
                }
                box.addView(a.pad(a.text("已完成 " + done + " / " + tasks.size() + "  ·  点选任务，带入反馈草稿", 13, accent, true), 4, 13), W, H);
                int visible = 0;
                for (int status : new int[]{1, 0, 2}) {
                    for (int i = 0; i < tasks.size(); i++) {
                        if (states.get(i) != status || visible >= 80) continue;
                        visible++;
                        String name = tasks.get(i);
                        String label = new String[]{"待办", "进行中", "已完成"}[status];
                        choice(box, status == 2 ? "check_circle" : "spark", name, label, () -> {
                            d.dismiss();
                            if (!r.alive()) return;
                            r.composer.append((r.composer.length() == 0 ? "" : "\n") + "《任务清单》" + label + " · " + name + "\n反馈：");
                            r.composer.setSelection(r.composer.length());
                            r.composer.requestFocus();
                        });
                    }
                }
                if (tasks.size() > visible) box.addView(a.text("其余任务请打开原文查看", 13, muted, false));
                choice(box, "task_doc", "打开原文", "task.md", () -> { d.dismiss(); r.artifact("task.md"); });
            };
            if (a.demo()) cb.done(Sample.json("text", Sample.artifact("task.md")), null);
            else a.request(r.path("artifact") + "&name=task.md", null, cb);
        }
        void overview() {
            LinearLayout list = a.col();
            Dialog d = sheet("总览", list);
            if (!r.history()) choice(list, "diff_badge", "审查改动", "Git", () -> {
                d.dismiss(); r.save(true); a.fromThread = true; a.query = ""; a.changedOnly = true; a.nav(5);
            });
            if (!r.history()) choice(list, "files", "浏览项目文件", "", () -> { d.dismiss(); files(); });
            choice(list, "work", "切换项目会话", project(), () -> { d.dismiss(); r.switcher(); });
            choice(list, "external_link", "在 Antigravity 中打开", "", () -> { d.dismiss(); r.original(); });
            rule(list);
            JSONArray docs = a.topic().optJSONArray("artifacts");
            list.addView(a.pad(a.text("成果  ·  " + (docs == null ? 0 : docs.length()), 13, muted, true), 4, 14));
            if (docs != null) {
                for (int i = 0; i < docs.length(); i++) {
                    String name = docs.optString(i);
                    choice(list, artifactIcon(name), r.artifactName(name), "", () -> { d.dismiss(); r.artifact(name); });
                }
            }
        }
    }

    // --- DSH Studio Workspace (Atomic Light <-> Dark Toggle + 5-State ComposerCta) ---
    static final class Harness extends Studio {
        final HarnessBoard board = new HarnessBoard(this);
        String dshAction = "send"; // send | steer | queue

        Harness(Reader r) { this(r, false); }
        Harness(Reader r, boolean dark) { super(r, dark ? Tokens.DSH_DARK : Tokens.DSH); }

        int bodySize() { return 17; }
        void header() {
            LinearLayout bar = top();
            heading(bar, topic(), "DeepSeek Harness   ·   " + project());
            // Atomic Light <-> Dark Studio toggle preserving draft & scroll anchor (0px drift!)
            bar.addView(icon(palette.light ? "moon" : "sun",
                    palette.light ? "切换 DSH 深色工作室" : "切换 DSH 浅色工作室",
                    ink, a::toggleDshDarkTheme));
            menu(bar);
            LinearLayout tabs = a.pad(a.row(), 12, 1);
            board.tabs(tabs);
            a.root.addView(tabs, W, H);
            a.gap(a.root, 6);
            rule(a.root);
        }
        void beforeResponse(LinearLayout box, JSONObject item) {
            LinearLayout by = a.row();
            by.addView(a.brandMark("dsh", palette.light), a.dp(26), a.dp(26));
            a.space(by, 9);
            String label = item.optString("model", a.topic().optString("model", "DeepSeek Harness"));
            String src = item.optString("injectionSource", "");
            if (!src.isEmpty() && !"unknown".equals(src) && !"user".equals(src)) {
                label += "  ·  " + src;
            }
            a.stretch(by, a.trim(a.text(label, 15, ink, true), 1));
            box.addView(by, W, H);
            a.gap(box, 10);
        }
        // DSH double-layered nested tool box (outer 16dp card -> inner 8dp bordered box inset 12dp + non-overlapping exit badge)
        void activity(LinearLayout card, JSONObject m, boolean open, Runnable toggle) {
            LinearLayout outer = a.pad(a.col(), 12, 10);
            outer.setBackground(SurfaceCraft.card(panel, edge, palette.rimHighlight, a.dp(16)));
            LinearLayout inner = a.pad(a.col(), 10, 6);
            inner.setBackground(SurfaceCraft.card(bg, palette.edgeStrong, palette.rimHighlight, a.dp(8)));

            LinearLayout topLine = a.row();
            topLine.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            topLine.addView(a.icon("work", accent), a.dp(17), a.dp(17));
            a.space(topLine, 8);
            a.stretch(topLine, a.trim(a.text("工具调用  ·  " + m.optInt("count", 1) + " 项", 14, ink, true), 1));
            if (m.has("exitCode") && !m.isNull("exitCode")) {
                int ec = m.optInt("exitCode");
                int badgeFg = ec == 0 ? palette.info : palette.danger;
                int badgeBg = ec == 0 ? palette.infoBg : palette.dangerBg;
                TextView ecBadge = a.pad(a.text("exit " + ec, 11, badgeFg, true), 7, 3);
                Presence.applyTabularNums(ecBadge);
                ecBadge.setBackground(SurfaceCraft.card(badgeBg, badgeFg, Color.TRANSPARENT, a.dp(4)));
                a.space(topLine, 6);
                topLine.addView(ecBadge);
            }
            a.space(topLine, 6);
            topLine.addView(a.icon(open ? "chevron_down" : "chevron_right", muted), a.dp(15), a.dp(15));
            a.action(topLine, toggle, Color.TRANSPARENT, 6);
            inner.addView(topLine, W, H);
            if (open) {
                TextView detail = a.pad(r.rich().label(m.optString("text"), 13, ink, false), 6, 6);
                inner.addView(detail, W, H);
            }
            outer.addView(inner, W, H);
            card.addView(outer, W, H);
        }
        void compose() {
            LinearLayout line = inputBox(23);
            line.addView(icon("book", "阅读工具", accent, this::shelf));
            a.space(line, 6);
            line.addView(slash());
            context(line);
            model.setOnClickListener(v -> board.open("turns"));
            if (!r.history()) line.addView(icon("files", "项目文件", muted, this::files));
            send(line, accent, palette.accentInk);
        }
        void update(String state, String label, String hint) {
            super.update(state, label, "写草稿，/ 查看任务、交付物与用量");
            model.setText("DeepSeek Harness");
            model.setCompoundDrawablePadding(a.dp(4));
            model.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    SurfaceCraft.iconDrawable("chevron_down", muted, a.dp(14)), null);
            board.refresh();
            board.paint();
        }
        void handoff() {
            LinearLayout box = a.col();
            Dialog d = sheet("继续 DeepSeek Harness 会话", box);
            String web = a.topic().optString("dshWeb");
            if (web.startsWith("https://")) {
                choice(box, "external_link", "打开官方 DSH Web", "", () -> { d.dismiss(); a.goApp(null, web); });
                board.small(box, web);
            } else {
                board.small(box, "未设置 DSH Web。可在电脑端启用零改造 DSH 桥接或配置 HTTPS 地址。");
            }
            choice(box, "link", "打开 DSH Go", "第三方", () -> { d.dismiss(); a.goApp("io.github.ccch1mneyyy.dsh_app", null); });
            board.small(box, "在原应用手动选择电脑与会话，不会自动发送草稿。");
        }
        void timeline() {
            LinearLayout list = a.col();
            Dialog d = sheet("已载入的执行轨迹", list);
            for (int i = r.rows.size() - 1; i >= 0; i--) {
                JSONObject item = r.rows.get(i);
                final int index = i;
                String role = item.optString("role");
                String title = item.optString("text").replaceAll("\\s+", " ");
                choice(list, role.equals("activity") ? "work" : role.equals("me") ? "chats" : "terminal",
                        title.substring(0, Math.min(title.length(), 65)), r.clock(item),
                        () -> {
                            d.dismiss();
                            if (role.equals("activity")) {
                                r.opened.add(item.optLong("id"));
                                r.adapter.notifyDataSetChanged();
                            }
                            r.feed.setSelectionFromTop(index + 1, 0);
                        });
            }
        }
    }
}
