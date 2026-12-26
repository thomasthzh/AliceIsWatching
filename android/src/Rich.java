package studio.prism.deck;

import android.content.*;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.graphics.Color;
import android.text.*;
import android.text.style.*;
import android.text.method.LinkMovementMethod;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.regex.*;
import org.json.*;
import static studio.prism.deck.Main.*;

// Pure-native Markdown, GFM table, numbered code & gutter-separated dynamic diff renderer (no HTML, no JS).
// P0-03: Replaces Markdown checkboxes with custom-drawn SurfaceCraft.CheckBoxSpan (zero decorative Unicode icons).
// Preserves user prose Unicode/Emoji completely intact.
final class Rich {
    final Main a;
    final Tokens.Palette palette;
    final int size, accent, ink, plate;
    final boolean light;
    final boolean wrap;
    final String search;

    static final Pattern INLINE = Pattern.compile("\\*\\*[^\n]+?\\*\\*|`[^`\n]+`|\\[[^\\]\n]{1,180}\\]\\(https://[^\\s)]+\\)");
    static final Pattern HEAD = Pattern.compile("^#{1,5}\\s+(.+)$");
    static final Pattern ROW = Pattern.compile("^\\|?\\s*:?-{2,}[-:\\s|]*$");
    static final Pattern CHECK_DONE = Pattern.compile("^\\s*[-*+] \\[[xX]]\\s*(.*)$");
    static final Pattern CHECK_TODO = Pattern.compile("^\\s*[-*+] \\[ ]\\s*(.*)$");
    static final Pattern BULLET = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    static final Pattern WORDS = Pattern.compile("\"[^\\n\"]*\"|//[^\\n]*|\\b(?:class|const|let|fun|val|var|function|static|int|public|private|final|void|for|if|else|return|true|false|null|async|await|def|import|new|[0-9]+)\\b");

    Rich(Main a, int size, int c, boolean wrap, String query) {
        this.a = a;
        this.size = size;
        this.accent = c;
        this.wrap = wrap;
        this.search = query == null ? "" : query;
        this.palette = a.reader == null ? Tokens.CODEX : a.reader.ui.palette;
        this.light = palette.light;
        this.ink = a.reader == null ? Tokens.SHELL_INK : a.reader.ui.ink;
        this.plate = a.reader == null ? Tokens.SHELL_SURFACE : a.reader.ui.panel;
    }

    void copy(String s) {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AliceIsWatching", s));
            a.toast("已复制原文");
        }
    }

    void mark(SpannableStringBuilder b) {
        if (search.isEmpty()) return;
        Matcher m = Pattern.compile(Pattern.quote(search), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(b);
        int count = 0;
        while (m.find() && count++ < 200) {
            b.setSpan(new BackgroundColorSpan(0xff79462c), m.start(), m.end(), 33);
            b.setSpan(new ForegroundColorSpan(Color.WHITE), m.start(), m.end(), 33);
        }
    }

    static void span(SpannableStringBuilder b, Object s, int p) {
        if (p < b.length()) b.setSpan(s, p, b.length(), 33);
    }

    SpannableStringBuilder inline(String s) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        int end = 0;
        Matcher m = INLINE.matcher(s);
        while (m.find()) {
            b.append(s, end, m.start());
            String token = m.group();
            int p = b.length();
            end = m.end();
            if (token.startsWith("`")) {
                b.append(token.substring(1, token.length() - 1));
                span(b, new TypefaceSpan("monospace"), p);
                span(b, new ForegroundColorSpan(accent), p);
                span(b, new BackgroundColorSpan(light ? palette.bubble : palette.elevated), p);
            } else if (token.startsWith("**")) {
                b.append(token.substring(2, token.length() - 2));
                span(b, new StyleSpan(Typeface.BOLD), p);
            } else {
                int k = token.indexOf("](");
                String url = token.substring(k + 2, token.length() - 1);
                b.append(token.substring(1, k));
                span(b, new ClickableSpan() {
                    public void onClick(View v) { a.goApp(null, url); }
                    public void updateDrawState(TextPaint paint) {
                        paint.setColor(accent);
                        paint.setUnderlineText(true);
                    }
                }, p);
            }
        }
        b.append(s.substring(end));
        mark(b);
        return b;
    }

    TextView label(String s, int sp, int color, boolean bold) {
        TextView v = a.text("", sp, color, bold);
        v.setLineSpacing(a.dp(5), 1.06f);
        v.setTextIsSelectable(true);
        SpannableStringBuilder b = inline(s);
        v.setText(b);
        if (b.getSpans(0, b.length(), ClickableSpan.class).length > 0) {
            v.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return v;
    }

    // P0-03: Custom-drawn SurfaceCraft.CheckBoxSpan for Markdown task list items.
    private TextView checklistRow(boolean checked, String bodyText) {
        TextView v = a.text("", size, ink, false);
        v.setLineSpacing(a.dp(5), 1.06f);
        v.setTextIsSelectable(true);
        SpannableStringBuilder b = new SpannableStringBuilder(" ");
        int iconColor = checked ? accent : palette.muted;
        b.setSpan(new SurfaceCraft.CheckBoxSpan(checked, iconColor, a.dp(16), a.dp(8)), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.append(inline(bodyText));
        v.setText(b);
        if (b.getSpans(0, b.length(), ClickableSpan.class).length > 0) {
            v.setMovementMethod(LinkMovementMethod.getInstance());
        }
        return v;
    }

    // Streaming-safe Markdown builder: unclosed fences render cleanly while tail block is still streaming.
    void build(LinearLayout parent, String s) {
        String[] lines = s.replace("\r", "").split("\n", -1);
        StringBuilder prose = new StringBuilder();
        int blocks = 0;
        for (int i = 0; i < lines.length; ) {
            if (blocks >= 70) {
                flush(parent, prose);
                parent.addView(label(TextUtils.join("\n", Arrays.copyOfRange(lines, i, lines.length)), size, ink, false));
                break;
            }
            String raw = lines[i], line = raw.trim();
            if (line.startsWith("```") || line.startsWith("~~~")) {
                flush(parent, prose);
                String fence = line.substring(0, 3);
                String language = line.substring(3).trim();
                StringBuilder code = new StringBuilder();
                for (i++; i < lines.length && !lines[i].trim().startsWith(fence); i++) {
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                }
                code(parent, language, code.toString());
                if (i < lines.length) i++;
                blocks++;
                continue;
            }
            if (i + 1 < lines.length && line.contains("|") && lines[i + 1].contains("|") && ROW.matcher(lines[i + 1].trim()).matches()) {
                flush(parent, prose);
                ArrayList<String[]> rows = new ArrayList<>();
                for (int k = i; i < lines.length && lines[i].contains("|") && rows.size() < 50; i++) {
                    if (i != k + 1) rows.add(lines[i].trim().replaceAll("^\\||\\|$", "").split("\\|", -1));
                }
                table(parent, rows);
                blocks++;
                continue;
            }
            i++;
            Matcher h = HEAD.matcher(line);
            if (h.matches()) {
                flush(parent, prose);
                if (parent.getChildCount() > 0) a.gap(parent, 5);
                parent.addView(label(h.group(1), size + (line.startsWith("###") ? 1 : 3), ink, true));
                a.gap(parent, 9);
                blocks++;
                continue;
            }
            if (line.isEmpty() || line.equals("---")) {
                if (prose.length() > 0) { flush(parent, prose); blocks++; }
                continue;
            }
            if (line.startsWith("> ")) {
                flush(parent, prose);
                TextView t = label(line.substring(2), size - 1, palette.muted, false);
                a.pad(t, 12, 10);
                t.setBackground(SurfaceCraft.card(plate, palette.edge, palette.rimHighlight, a.dp(Tokens.RADIUS_SM)));
                parent.addView(t, W, H);
                a.gap(parent, 10);
                blocks++;
                continue;
            }
            Matcher cd = CHECK_DONE.matcher(raw);
            if (cd.matches()) {
                flush(parent, prose);
                parent.addView(checklistRow(true, cd.group(1)), W, H);
                a.gap(parent, 6);
                blocks++;
                continue;
            }
            Matcher ct = CHECK_TODO.matcher(raw);
            if (ct.matches()) {
                flush(parent, prose);
                parent.addView(checklistRow(false, ct.group(1)), W, H);
                a.gap(parent, 6);
                blocks++;
                continue;
            }
            if (prose.length() > 0) prose.append('\n');
            Matcher bm = BULLET.matcher(raw);
            prose.append(bm.matches() ? ("-  " + bm.group(1)) : raw);
        }
        flush(parent, prose);
    }

    void flush(LinearLayout p, StringBuilder b) {
        if (b.length() == 0) return;
        p.addView(label(b.toString(), size, ink, false), W, H);
        a.gap(p, 11);
        b.setLength(0);
    }

    void table(LinearLayout parent, List<String[]> rows) {
        HorizontalScrollView sc = new HorizontalScrollView(a);
        sc.setFillViewport(true);
        TableLayout grid = new TableLayout(a);
        grid.setStretchAllColumns(true);
        grid.setBackground(SurfaceCraft.card(plate, palette.edge, palette.rimHighlight, a.dp(Tokens.RADIUS_SM)));
        for (int i = 0; i < rows.size(); i++) {
            TableRow r = new TableRow(a);
            String[] cols = rows.get(i);
            if (cols.length > 12) {
                parent.addView(label(TextUtils.join(" | ", cols), size - 1, ink, false));
                continue;
            }
            for (String v : cols) {
                TextView t = a.pad(label(v.trim(), size - 2, i == 0 ? accent : ink, i == 0), 11, 8);
                t.setMaxWidth(a.dp(200));
                r.addView(t);
            }
            grid.addView(r);
        }
        sc.addView(grid, H, H);
        parent.addView(sc, W, H);
        a.gap(parent, 12);
    }

    // Gutter-separated Protocol v2 NumberedDiff renderer: line numbers are non-selectable so copying grabs pure code!
    void renderNumberedDiff(LinearLayout parent, JSONObject diffObj) {
        if (diffObj == null) return;
        LinearLayout box = a.col();
        box.setBackground(SurfaceCraft.card(palette.surface, palette.edge, palette.rimHighlight, a.dp(Tokens.RADIUS_MD)));
        LinearLayout head = a.pad(a.row(), 13, 8);
        String filePath = diffObj.optString("filePath", "DIFF");
        a.stretch(head, a.trim(a.text(filePath, 12, palette.ink, true), 1));
        TextView plus = a.text("+" + diffObj.optInt("addedLines"), 12, palette.diffAddText, true);
        TextView minus = a.text(" -" + diffObj.optInt("removedLines"), 12, palette.diffDelText, true);
        Presence.applyTabularNums(plus);
        Presence.applyTabularNums(minus);
        head.addView(plus);
        head.addView(minus);
        box.addView(head, W, H);
        a.line(box);

        if (diffObj.optBoolean("isEmpty")) {
            box.addView(a.pad(a.text("空 Diff（无实质代码变更）", 13, palette.muted, false), 13, 12), W, H);
            parent.addView(box, W, H);
            a.gap(parent, 12);
            return;
        }

        SpannableStringBuilder gutterSb = new SpannableStringBuilder();
        SpannableStringBuilder codeSb = new SpannableStringBuilder();
        StringBuilder rawCopy = new StringBuilder();
        JSONArray hunks = diffObj.optJSONArray("hunks");
        if (hunks != null) {
            for (int i = 0; i < hunks.length(); i++) {
                JSONObject hk = hunks.optJSONObject(i);
                if (hk == null) continue;
                String hdr = hk.optString("header");
                gutterSb.append("         \n");
                int hp = codeSb.length();
                codeSb.append(hdr).append('\n');
                rawCopy.append(hdr).append('\n');
                codeSb.setSpan(new ForegroundColorSpan(palette.diffHunkText), hp, codeSb.length(), 33);
                codeSb.setSpan(new BackgroundColorSpan(palette.diffHunkBg), hp, codeSb.length(), 33);

                JSONArray lines = hk.optJSONArray("lines");
                if (lines == null) continue;
                for (int j = 0; j < lines.length(); j++) {
                    JSONObject ln = lines.optJSONObject(j);
                    if (ln == null) continue;
                    String k = ln.optString("kind", "ctx");
                    String oldS = ln.isNull("oldLine") ? "" : String.valueOf(ln.optInt("oldLine"));
                    String newS = ln.isNull("newLine") ? "" : String.valueOf(ln.optInt("newLine"));
                    String txt = ln.optString("text");
                    String prefix = "add".equals(k) ? "+" : "del".equals(k) ? "-" : " ";
                    rawCopy.append(prefix).append(txt).append('\n');

                    gutterSb.append(String.format(Locale.ROOT, "%4s %4s\n", oldS, newS));
                    int bodyStart = codeSb.length();
                    codeSb.append(prefix).append(txt).append('\n');
                    int fg = "add".equals(k) ? palette.diffAddText : "del".equals(k) ? palette.diffDelText : palette.ink;
                    codeSb.setSpan(new ForegroundColorSpan(fg), bodyStart, codeSb.length(), 33);
                    if ("add".equals(k)) codeSb.setSpan(new BackgroundColorSpan(palette.diffAddBg), bodyStart, codeSb.length(), 33);
                    if ("del".equals(k)) codeSb.setSpan(new BackgroundColorSpan(palette.diffDelBg), bodyStart, codeSb.length(), 33);
                }
            }
        }
        LinearLayout splitRow = a.row();
        splitRow.setGravity(Gravity.TOP);
        TextView gutterTv = a.pad(a.text("", Math.max(12, size - 3), palette.muted, false), 8, 10);
        gutterTv.setTypeface(Typeface.MONOSPACE);
        Presence.applyTabularNums(gutterTv);
        gutterTv.setTextIsSelectable(false);
        gutterTv.setText(gutterSb);
        splitRow.addView(gutterTv, H, H);

        TextView codeTv = a.pad(a.text("", Math.max(12, size - 3), palette.ink, false), 8, 10);
        codeTv.setTypeface(Typeface.MONOSPACE);
        Presence.applyTabularNums(codeTv);
        codeTv.setTextIsSelectable(true);
        codeTv.setText(codeSb);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.addView(codeTv, H, H);
        splitRow.addView(hs, new LinearLayout.LayoutParams(0, H, 1f));
        box.addView(splitRow, W, H);

        TextView copyBtn = a.pad(a.text("复制补丁原文", 13, accent, true), 13, 10);
        copyBtn.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        copyBtn.setGravity(Gravity.CENTER_VERTICAL);
        copyBtn.setOnClickListener(v -> copy(rawCopy.toString()));
        box.addView(copyBtn, W, H);
        parent.addView(box, W, H);
        a.gap(parent, 12);
    }

    void code(LinearLayout parent, String language, String source) {
        LinearLayout box = a.col();
        int codeBg = light ? 0xff161e30 : 0xff101116;
        box.setBackground(SurfaceCraft.card(codeBg, palette.edge, Tokens.SHELL_RIM_HIGHLIGHT, a.dp(Tokens.RADIUS_MD)));
        LinearLayout head = a.pad(a.row(), 13, 0);
        TextView lang = a.trim(a.text(language.isEmpty() ? "CODE" : language.toUpperCase(Locale.ROOT), 11, Tokens.SHELL_MUTED, true), 1);
        lang.setLetterSpacing(.07f);
        a.stretch(head, lang);
        TextView copy = a.pad(a.text("复制", 13, light ? 0xffa8ccff : accent, true), 10, 12);
        copy.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        copy.setGravity(Gravity.CENTER);
        copy.setOnClickListener(v -> copy(source));
        head.addView(copy);
        box.addView(head);
        a.line(box);

        TextView code = a.pad(a.text("", Math.max(13, size - 3), 0xffdde2ec, false), 13, 12);
        code.setTypeface(Typeface.MONOSPACE);
        Presence.applyTabularNums(code);
        code.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        code.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        code.setTextIsSelectable(true);
        code.setLineSpacing(a.dp(5), 1);

        SpannableStringBuilder b = new SpannableStringBuilder(source);
        boolean isDiff = "diff".equalsIgnoreCase(language) || source.startsWith("diff --git");
        if (isDiff) {
            Matcher m = Pattern.compile("(?m)^[-+@].*$").matcher(source);
            while (m.find()) {
                int c = m.group().startsWith("+") ? Tokens.CODEX.diffAddText
                        : m.group().startsWith("-") ? Tokens.CODEX.diffDelText : Tokens.CODEX.diffHunkText;
                b.setSpan(new ForegroundColorSpan(c), m.start(), m.end(), 33);
            }
        } else {
            Matcher m = WORDS.matcher(source);
            int n = 0;
            while (m.find() && n++ < 800) {
                String w = m.group();
                int c = w.startsWith("\"") ? Tokens.SHELL_SUCCESS
                        : w.startsWith("//") ? Tokens.SHELL_MUTED
                        : Character.isDigit(w.charAt(0)) ? Tokens.SHELL_WARN : Tokens.SHELL_INFO;
                b.setSpan(new ForegroundColorSpan(c), m.start(), m.end(), 33);
            }
        }
        mark(b);
        code.setText(b);
        if (wrap) {
            box.addView(code, W, H);
        } else {
            HorizontalScrollView scroll = new HorizontalScrollView(a);
            scroll.setFillViewport(true);
            scroll.addView(code, H, H);
            box.addView(scroll, W, H);
        }
        parent.addView(box, W, H);
        a.gap(parent, 13);
    }
}
