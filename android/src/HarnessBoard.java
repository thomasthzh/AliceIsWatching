package studio.prism.deck;

import android.app.Dialog;
import android.view.View;
import android.widget.*;
import org.json.*;
import static studio.prism.deck.Main.*;

final class HarnessBoard {
    final Studio.Harness ui; final Reader r; final Main a;
    JSONObject data;
    TextView tasks, files, turns;
    String pending = "", error = "", requested = "";
    boolean busy;

    HarnessBoard(Studio.Harness ui) { this.ui = ui; r = ui.r; a = ui.a; }

    // Three Faces DSH Silhouette: 4-segment equal-width unified bordered ruler bar (任务 | 交付 | 轮次 | 轨迹)
    // with 3 vertical 1dp dividers and a 3dp bottom active indicator (zero horizontal scroll, zero min-width crush).
    void tabs(LinearLayout tabs) {
        tabs.setBackground(SurfaceCraft.card(ui.panel, ui.palette.edgeStrong, ui.palette.rimHighlight, a.dp(8)));
        tasks = segTab("任务", true, () -> open("todos"));
        files = segTab("交付", false, () -> open("files"));
        turns = segTab("轮次", false, () -> open("turns"));
        TextView trace = segTab("轨迹", false, ui::timeline);
        addSeg(tabs, tasks, true);
        addSeg(tabs, files, true);
        addSeg(tabs, turns, true);
        addSeg(tabs, trace, false);
    }

    private TextView segTab(String title, boolean selected, Runnable tap) {
        TextView t = a.pad(a.text(title, 12, selected ? ui.accent : ui.muted, selected), 2, 10);
        t.setGravity(android.view.Gravity.CENTER);
        t.setMinWidth(0);
        t.setMinimumWidth(0);
        t.setMinHeight(a.dp(Tokens.TOUCH_MIN_DP));
        t.setMaxLines(1);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setOnClickListener(v -> tap.run());
        return t;
    }

    private void addSeg(LinearLayout bar, TextView tab, boolean dividerRight) {
        LinearLayout cell = a.col();
        cell.addView(tab, W, H);
        View indicator = new View(a);
        indicator.setBackgroundColor(tab == tasks ? ui.accent : android.graphics.Color.TRANSPARENT);
        cell.addView(indicator, W, a.dp(3));
        bar.addView(cell, new LinearLayout.LayoutParams(0, H, 1f));
        if (dividerRight) {
            View div = new View(a);
            div.setBackgroundColor(ui.edge);
            bar.addView(div, Math.max(1, a.dp(1)), W);
        }
    }

    void refresh() {
        if (tasks == null || r.local || busy || a.offline || !r.alive()) return;
        String rev = a.topic().optString("rev");
        if (rev.equals(requested) && pending.isEmpty()) return;
        requested = rev; busy = true;
        Main.Answer cb = (o, e) -> {
            busy = false; if (!r.alive()) return;
            String next = pending; pending = "";
            if (e != null || o == null || !rev.equals(o.optString("rev"))) {
                data = null; error = e == null ? "记录有更新，点击重新读取" : e;
                tasks.setText("任务"); files.setText("交付物"); turns.setText("轮次");
                ui.model.setText("记录已变化 · 点此刷新");
                if (!next.isEmpty()) a.toast(error); return;
            }
            data = o; error = ""; paint();
            if (!next.isEmpty()) show(next);
        };
        if (a.demo()) cb.done(Sample.board(), null); else a.request(r.path("harness"), null, cb);
    }

    JSONArray list(String kind) {
        JSONArray arr = data == null ? null : data.optJSONArray(kind);
        return arr == null ? new JSONArray() : arr;
    }

    String count(int n) { return n == 0 ? "" : " " + n; }

    void paint() {
        if (tasks == null || ui.model == null || data == null) return;
        JSONArray todo = list("todos"); int done = 0, active = 0;
        for (int i = 0; i < todo.length(); i++) {
            String s = todo.optJSONObject(i).optString("status");
            if ("completed".equals(s)) done++;
            if ("in_progress".equals(s)) active++;
        }
        tasks.setText(todo.length() > 0 ? "任务 " + done + "/" + todo.length() : "任务");
        Presence.applyTabularNums(tasks);
        files.setText("交付" + count(list("files").length()));
        turns.setText("轮次" + count(list("turns").length()));
        String source = data.optString("origin");
        String kind = source.equals("side") ? "侧会话" : source.equals("subagent") ? "子代理" : source.equals("rewind") ? "回退分支" : "DSH";
        String name = a.topic().optString("model", "DeepSeek");
        ui.model.setText(kind + " · " + (active > 0 ? active + " 项进行中" : name));
        ui.model.setCompoundDrawablePadding(a.dp(4));
        ui.model.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                SurfaceCraft.iconDrawable("chevron_down", ui.muted, a.dp(14)), null);
        ui.model.setContentDescription("查看 DeepSeek Harness 轮次、步骤与用量");
    }

    void open(String kind) {
        if (a.offline && data == null) { a.toast("重连电脑后可读取任务与交付物"); return; }
        if (data != null && requested.equals(a.topic().optString("rev")) && requested.equals(data.optString("rev"))) { show(kind); return; }
        pending = kind; if (!busy) refresh();
    }

    void small(LinearLayout box, String text) {
        box.addView(a.pad(a.text(text, 13, ui.muted, false), 6, 10), W, H);
    }

    void append(String text) {
        if (!r.alive()) return;
        r.composer.append((r.composer.length() == 0 ? "" : "\n") + text);
        r.composer.requestFocus();
        r.composer.setSelection(r.composer.length());
    }

    String status(String s) {
        switch (s) {
            case "completed": return "完成";
            case "error": return "出错";
            case "aborted": return "终止";
            case "blocked": return "被阻止";
            case "max-tokens": return "达上限";
            case "interrupted": return "已中断";
            case "forked": return "分支";
            case "ended": return "已结束";
            default: return "未见结束";
        }
    }

    void show(String kind) {
        LinearLayout box = a.col(); JSONArray items = list(kind);
        boolean todo = kind.equals("todos"), files = kind.equals("files");
        Dialog d = ui.sheet(todo ? "DSH · 任务清单" : files ? "DSH · 交付物" : "DSH · 轮次记录", box);
        if (data.has("title")) small(box, data.optString("title"));
        if (data.optBoolean("partial") || data.optBoolean("todoTruncated")) {
            small(box, "当前仅展示近期可读记录，较早的事件可能不在此处。");
        }
        if (items.length() == 0) {
            small(box, todo && data.optBoolean("hasTodos") ? "最后一次清单已清空" : "本段日志未记录此类事件");
        } else if (todo) {
            small(box, "最后一次任务快照 · 点一项引用到草稿");
            for (String filter : new String[]{"in_progress", "pending", "completed"}) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject o = items.optJSONObject(i); if (!filter.equals(o.optString("status"))) continue;
                    String text = o.optString("content");
                    ui.choice(box, filter.equals("completed") ? "check_circle" : "work", text,
                            filter.equals("completed") ? "已完成" : filter.equals("pending") ? "待办" : "进行中",
                            () -> { d.dismiss(); append("关于任务「" + text + "」："); });
                }
            }
        } else if (files) {
            small(box, "按交付时间倒序 · 点文件引用到草稿，不读取外部路径");
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject o = items.optJSONObject(i); String name = o.optString("name"), desc = o.optString("description");
                String turn = o.has("turn") ? "第 " + o.optInt("turn") + " 轮" : "";
                ui.choice(box, "file", name, turn, () -> { d.dismiss(); append("请核对" + turn + "的交付物「" + name + "」："); });
                if (!desc.isEmpty()) small(box, desc); ui.rule(box);
            }
            if (!r.history()) ui.choice(box, "files", "浏览项目已跟踪文件", "", () -> { d.dismiss(); ui.files(); });
        } else {
            small(box, "点轮次回到原提问。用量为已记录步骤的输入 / 输出 token。");
            for (int i = items.length() - 1; i >= 0; i--) {
                JSONObject t = items.optJSONObject(i);
                String summary = "第 " + t.optInt("turn") + " 轮 · " + t.optString("title", "未记录提问");
                if (t.optString("mark").isEmpty()) {
                    small(box, summary + " · " + status(t.optString("status")));
                } else {
                    ui.choice(box, "terminal", summary, status(t.optString("status")), () -> {
                        if (!r.alive() || r.waiting || a.offline) { a.toast("等待会话同步"); return; }
                        d.dismiss(); r.requestedAnchor = t; r.load("restore");
                    });
                }
                String details = t.optInt("steps") + " 步 · " + t.optInt("calls") + " 次工具调用 · " + t.optInt("errors") + " 次失败";
                if (t.optBoolean("metered")) details += "\n" + t.optLong("input") + " / " + t.optLong("output") + " tokens";
                small(box, details); ui.rule(box);
            }
        }
    }
}
