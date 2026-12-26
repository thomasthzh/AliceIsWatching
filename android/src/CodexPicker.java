package studio.prism.deck;

import android.app.Dialog;
import android.view.*;
import android.widget.*;
import java.util.*;
import org.json.*;
import static studio.prism.deck.Main.*;
import static studio.prism.deck.Sample.json;

// A remembered choice is a request, not evidence that a provider accepted it.
// P0-03: Zero decorative Unicode symbols — uses neutral radio_selected/radio_empty, chevron_down, bolt via IconGlyph.
final class CodexPicker {
    final Studio.Codex ui;
    final Reader r;
    final Main a;
    JSONArray models;
    String model = "", effort = "", speed = "", approval = "";
    TextView grant;
    boolean loading;

    CodexPicker(Studio.Codex view) {
        ui = view; r = ui.r; a = ui.a;
        JSONObject saved = a.pocket.get(r.id).optJSONObject("codex");
        if (saved != null) {
            model = saved.optString("model"); effort = saved.optString("effort");
            speed = saved.optString("speed"); approval = saved.optString("approval");
        }
    }
    boolean enabled() { return !r.local && "resume".equals(r.mode()) && a.topic().optBoolean("controls"); }
    boolean writable() { return "workspace-write".equals(a.topic().optString("scope")); }
    boolean ready() {
        if (!enabled()) return model.isEmpty() && approval.isEmpty();
        return approval.isEmpty() || approval.equals("read") || writable()
                && (approval.equals("strict") || approval.equals("auto") && a.topic().optBoolean("autoReview"));
    }
    JSONObject request() {
        if (!enabled()) return null;
        return json("model", model, "effort", effort, "speed", speed, "approval", writable() ? approval : "read");
    }
    void consumeSpeed() {
        if (speed.isEmpty()) return;
        speed = ""; keep();
    }
    String confirmation() { return r.mode() + "|" + a.topic().optString("scope") + "|" + String.valueOf(request()); }
    void keep() {
        if (!enabled()) return;
        a.pocket.put(r.id, "codex", request()); a.pocket.schedule(); paint();
    }
    static String label(String id) {
        if (id.isEmpty()) return "继承";
        if (id.equals("xhigh")) return "Extra High";
        if (id.equals("priority")) return "Fast";
        if (id.equals("default")) return "标准";
        return id.substring(0, 1).toUpperCase(Locale.ROOT) + id.substring(1);
    }
    static String shortModel(String id) { return id.replace("gpt-", "GPT-").replace("-astra", " Astra").replace("-sol", " Sol"); }
    String policy() {
        if (!enabled()) return "只读记录";
        if (!ready()) return "重新选择";
        if (!writable() || "read".equals(approval)) return "只读";
        if ("strict".equals(approval)) return "严格审批";
        if ("auto".equals(approval)) return "自动审查";
        return "按需审批";
    }
    void paint() {
        if (ui.model == null || grant == null) return;
        String last = a.topic().optString("model");
        String name = model.isEmpty() ? (last.isEmpty() ? "模型" : shortModel(last)) : shortModel(model);
        String text = model.isEmpty() ? "沿用线程" : name + " · " + label(effort);
        if (!model.isEmpty() && a.getResources().getConfiguration().screenWidthDp < 385) {
            text = name.replace("GPT-", "").split(" ")[0] + " · " + label(effort);
        }
        boolean fastActive = !speed.isEmpty() && !speed.equals("default");
        if (loading) text = "读取模型中…";
        ui.model.setText(enabled() ? text : name + "  ·  历史");
        ui.model.setTextColor(model.isEmpty() ? ui.muted : ui.ink);
        ui.model.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        ui.model.setCompoundDrawablePadding(a.dp(4));
        ui.model.setCompoundDrawablesRelativeWithIntrinsicBounds(
                fastActive ? SurfaceCraft.iconDrawable("bolt", ui.accent, a.dp(14)) : null,
                null,
                enabled() ? SurfaceCraft.iconDrawable("chevron_down", ui.muted, a.dp(14)) : null,
                null);
        ui.model.setContentDescription(enabled() ? "选择模型、推理强度与速度：" + summary() : "历史模型：" + last);
        grant.setText(policy());
        grant.setCompoundDrawablePadding(a.dp(3));
        grant.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                SurfaceCraft.iconDrawable("chevron_down", ui.muted, a.dp(13)), null);
        grant.setContentDescription("权限与审批：" + policy());
    }
    String summary() {
        return (model.isEmpty() ? "模型及推理沿用线程" : shortModel(model) + " · " + label(effort))
                + "\n速度：" + label(speed) + "  /  " + policy();
    }
    void info(LinearLayout box, String text) {
        box.addView(a.pad(a.text(text, 13, ui.muted, false), 5, 10), W, H);
    }
    // P0-03: Neutral vector radio ring (radio_selected / radio_empty), NEVER fake green checkmark!
    void option(LinearLayout box, String name, String detail, boolean selected, Runnable action) {
        LinearLayout line = a.pad(a.row(), 12, 10);
        line.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
        LinearLayout caption = a.col();
        caption.addView(a.text(name, 15, ui.ink, true));
        if (!detail.isEmpty()) { a.gap(caption, 4); caption.addView(a.text(detail, 13, ui.muted, false)); }
        a.stretch(line, caption);
        a.space(line, 7);
        line.addView(a.icon(selected ? "radio_selected" : "radio_empty", selected ? ui.accent : ui.muted), a.dp(20), a.dp(20));
        a.action(line, action, selected ? ui.palette.elevated : 0x00000000, 12);
        box.addView(line, W, H);
        a.gap(box, 3);
    }
    void permissions() {
        if (!enabled()) { r.capabilities(); return; }
        LinearLayout box = a.col(); Dialog d = ui.sheet("权限与审批", box);
        info(box, writable() ? "电脑上限 · 项目工作区写入。以下只影响手机发起的新轮次。" : "电脑仅允许只读分析。写入与命令审批需在电脑开启。");
        option(box, "只读分析", "不可改项目；不接受沙箱外命令。", !writable() || "read".equals(approval), () -> choose(d, "read"));
        if (!writable()) return;
        option(box, "按需审批", "允许工作区写入；当 Codex 请求时由你审批。", approval.isEmpty(), () -> choose(d, ""));
        option(box, "严格审批", "允许工作区写入；非信任命令需申请。", approval.equals("strict"), () -> choose(d, "strict"));
        if (a.topic().optBoolean("autoReview")) {
            option(box, "自动审查", "Codex 审查代理作决定，可能允许沙箱外操作。", approval.equals("auto"), () -> choose(d, "auto"));
        }
        info(box, "手动审批只处理受支持的单次项目命令。切换不会处理正在等待的审批。");
    }
    void choose(Dialog d, String kind) { d.dismiss(); approval = kind; keep(); }
    void open(String section) {
        if (!enabled()) { r.capabilities(); return; }
        if (loading) return;
        if (a.offline) { a.toast("重连后读取电脑模型目录"); return; }
        if (models != null) { show(section); return; }
        loading = true; paint();
        Main.Answer cb = (result, err) -> {
            loading = false; if (!r.alive()) return; paint();
            if (err != null) { a.toast(err); return; }
            models = result.optJSONArray("models");
            if (models == null || models.length() == 0) { models = null; a.toast("电脑未返回可用模型"); return; }
            show(section);
        };
        if (a.demo()) cb.done(Sample.catalog(), null); else a.request(r.path("models"), null, cb);
    }
    JSONObject selected() {
        for (int i = 0; models != null && i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            if (m.optString("model").equals(model)) return m;
        }
        return null;
    }
    void show(String section) {
        JSONObject current = selected();
        if (current != null && !section.equals("model")) {
            if (section.equals("speed")) speeds(current); else efforts(current);
            return;
        }
        LinearLayout box = a.col(); Dialog d = ui.sheet(a.demo() ? "模型 · 离线演示" : "选择 Codex 模型", box);
        info(box, "上次记录：" + a.topic().optString("model", "未知") + "  " + a.topic().optString("effort")
                + (section.equals("speed") ? "\n先选模型，再选择它支持的速度。" : "\n选择后设置推理强度；速度单独选择。"));
        option(box, "沿用线程", "不覆盖模型、推理或速度", model.isEmpty(), () -> { model = effort = speed = ""; d.dismiss(); keep(); });
        for (int i = 0; i < models.length(); i++) {
            JSONObject m = models.optJSONObject(i);
            String id = m.optString("model");
            JSONArray efforts = m.optJSONArray("efforts");
            String detail = efforts == null ? "" : available(efforts);
            option(box, m.optString("name", id), detail, model.equals(id), () -> {
                d.dismiss();
                if (section.equals("speed")) speeds(m); else efforts(m);
            });
        }
        box.addView(ui.link("重新读取目录", ui.accent, () -> { d.dismiss(); models = null; open("model"); }), W, H);
    }
    String available(JSONArray list) {
        ArrayList<String> parts = new ArrayList<>();
        for (int j = 0; j < list.length(); j++) parts.add(label(list.optString(j)));
        return String.join(" · ", parts);
    }
    void setModel(JSONObject m) {
        if (!model.equals(m.optString("model"))) {
            model = m.optString("model"); effort = m.optString("default"); speed = "";
        }
    }
    void efforts(JSONObject m) {
        LinearLayout box = a.col(); Dialog d = ui.sheet("推理强度 · " + m.optString("name"), box);
        info(box, "这是推理深度，不是响应速度。更高档位可能消耗更多额度。");
        JSONArray levels = m.optJSONArray("efforts");
        if (levels == null || levels.length() == 0) {
            option(box, "使用模型默认值", "", true, () -> { d.dismiss(); setModel(m); effort = ""; keep(); });
        } else for (int i = 0; i < levels.length(); i++) {
            String id = levels.optString(i);
            String desc = id.equals("ultra") ? "适合拆分的复杂任务，可并行委派子代理"
                    : id.equals("max") ? "加深单任务推理"
                    : id.equals(m.optString("default")) ? "模型默认" : "";
            option(box, label(id), desc, model.equals(m.optString("model")) && id.equals(effort), () -> {
                d.dismiss(); setModel(m); effort = id; keep();
            });
        }
        ui.rule(box); ui.choice(box, "bolt", "单轮速度", model.equals(m.optString("model")) ? label(speed) : "继承", () -> { d.dismiss(); speeds(m); });
    }
    void speeds(JSONObject m) {
        LinearLayout box = a.col(); Dialog d = ui.sheet("单轮速度 · " + m.optString("name"), box);
        info(box, "加速可能增加用量，与 Ultra 推理独立。确认发送后重置速度选择；切换模型采用新模型的默认推理。");
        String prev = model.equals(m.optString("model")) ? speed : "";
        option(box, "继承线程速度", "", prev.isEmpty(), () -> { setModel(m); speed = ""; d.dismiss(); keep(); });
        option(box, "标准", "", prev.equals("default"), () -> { setModel(m); speed = "default"; d.dismiss(); keep(); });
        JSONArray tiers = m.optJSONArray("speeds");
        if (tiers != null) for (int i = 0; i < tiers.length(); i++) {
            JSONObject tier = tiers.optJSONObject(i); String id = tier.optString("id");
            option(box, tier.optString("name", label(id)), id, prev.equals(id), () -> {
                d.dismiss(); setModel(m); speed = id; keep();
            });
        }
    }
    void status() {
        LinearLayout box = a.col(); ui.sheet("Codex · 当前线程", box);
        JSONObject t = a.topic(), w = r.work();
        info(box, r.a.proj().optString("name") + " / " + t.optString("ref") + "\n" + a.relay.category(t));
        info(box, "历史记录\n" + t.optString("model", "未知") + "  " + t.optString("effort"));
        if (enabled()) info(box, "下次发送\n" + summary());
        JSONObject c = w.optJSONObject("selected");
        if (w.optBoolean("started")) {
            info(box, "最近一次手机请求 · 已启动\n" + w.optString("activeModel", "沿用线程")
                    + (c == null ? "" : " · " + label(c.optString("effort")) + " · " + label(c.optString("speed")) + "\n审批：" + c.optString("approval", "ask"))
                    + "\n" + w.optString("note"));
        }
        if (!w.optString("plan").isEmpty()) info(box, w.optString("plan"));
    }
}
