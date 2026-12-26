package studio.prism.deck;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;
import static studio.prism.deck.Main.*;

// Attention Inbox & Approval Relay (P0-03, P0-04, P0-07, P0-08).
// Tap-to-send removed: tapping an approval card opens an explicit review dialog or session.
// High-risk approvals wire HoldApproveButton (WCAG 2.5.2 release-in-bounds 800ms -> 待回执).
// Zero decorative Unicode icons: uses IconGlyph / SurfaceCraft exclusively.
final class Relay {
    static final long HIGH_RISK_HOLD_MS = MotionPolicy.SAFETY_HOLD_CONFIRM_MS;

    final Main a;
    LinearLayout host;
    boolean only;
    JSONObject desktop;
    String signature = "";

    Relay(Main a) { this.a = a; }

    static JSONObject work(JSONObject t) {
        JSONObject w = t.optJSONObject("work");
        return w == null ? new JSONObject() : w;
    }
    static String id(JSONObject t) { return t.optString("identity", t.optString("key")); }
    static String state(JSONObject t) { return work(t).optString("state"); }
    static boolean overdue(JSONObject w) {
        return w.optLong("deadline") > 0 && w.optLong("deadline") <= System.currentTimeMillis();
    }
    static String left(JSONObject w) {
        long end = w.optLong("deadline");
        if (end == 0) return "";
        long s = Math.max(0, (end - System.currentTimeMillis() + 999) / 1000);
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }
    static boolean desktopOpen(JSONObject t) {
        return "open".equals(t.optString("turn")) && !"running".equals(state(t)) && !"approval".equals(state(t));
    }
    static boolean uncertain(JSONObject t) {
        return t.optString("mode").equals("resume") && !"closed".equals(t.optString("turn"))
                && !"open".equals(t.optString("turn")) && !"running".equals(state(t)) && !"approval".equals(state(t));
    }
    static boolean approval(JSONObject t) { return state(t).equals("approval") && !overdue(work(t)); }
    boolean draft(JSONObject t) { return !a.pocket.draft(id(t)).trim().isEmpty(); }

    String category(JSONObject t) {
        if (t.optBoolean("invalid")) return "需重选";
        if (a.pocket.verifying(t)) return "操作待核对";
        if (approval(t)) return "等你审批";
        if (a.pocket.outstanding(id(t))) return "待核对";
        if (desktopOpen(t)) return "电脑轮次未结束";
        if (uncertain(t)) return "电脑状态待确认";
        switch (state(t)) {
            case "approval": return "审批到期";
            case "pending": return overdue(work(t)) ? "待发过期" : "待领取";
            case "running": return "手机发起 · 执行中";
            case "delivering": return "交接中";
            case "handed": return "Hook 已领取（未确认执行）";
            case "error": return "需检查";
            case "expired": return "已过期";
            case "unknown": return "回执待核对";
        }
        String agentState = t.optString("agentState", "");
        if (!agentState.isEmpty()) {
            return Presence.AgentControlState.from(agentState).label;
        }
        // P0-07: Do NOT infer live hook status from historical hookAt timestamp!
        if ("queue".equals(t.optString("mode"))) {
            return "connected".equals(t.optString("hookState")) ? "Hook 已就绪 · 可排队" : "等待 Hook 接入";
        }
        if ("resume".equals(t.optString("mode"))) return "可申请续聊";
        if (Presence.AgentKind.from(t.optString("agent")) == Presence.AgentKind.DSH) {
            return t.has("dshWeb") ? "打开 DSH Web" : "查看任务与交付";
        }
        return "只读";
    }

    int rank(JSONObject t) {
        if (t.optBoolean("invalid")) return 9;
        if (a.pocket.verifying(t)) return 1;
        if (approval(t)) return 0;
        if (a.pocket.outstanding(id(t))) return 1;
        if (state(t).equals("error") || state(t).equals("expired") || state(t).equals("unknown")) return 2;
        if (state(t).equals("pending") && !overdue(work(t))) return 3;
        return 9;
    }

    boolean changed(JSONObject t) {
        String seen = a.pocket.get(id(t)).optString("seen");
        return !seen.isEmpty() && !t.optString("tail").isEmpty() && !seen.equals(t.optString("tail"));
    }

    void mount() {
        host = a.pad(a.col(), 20, 0);
        a.root.addView(host, W, H);
        signature = "";
    }

    void update() {
        if (host == null || a.screen != 1) return;

        long nowMono = SystemClock.elapsedRealtime();
        List<AttentionStore.Item> v2Items = a.attention.sortedActive(a.fleet.selectedMachineFilter(), nowMono);
        if (!v2Items.isEmpty()) {
            StringBuilder v2Sig = new StringBuilder("v2|").append(v2Items.size());
            for (int i = 0; i < Math.min(3, v2Items.size()); i++) {
                AttentionStore.Item it = v2Items.get(i);
                v2Sig.append('|').append(it.key.machineId).append(':').append(it.key.eventId)
                        .append(':').append(Signer.MonotonicClock.formatCountdown(it.remainingMs(nowMono)));
            }
            if (v2Sig.toString().equals(signature)) return;
            signature = v2Sig.toString();
            host.removeAllViews();
            for (int i = 0; i < Math.min(3, v2Items.size()); i++) {
                renderV2AttentionCard(v2Items.get(i), nowMono);
            }
            return;
        }

        ArrayList<JSONObject[]> worklist = new ArrayList<>();
        JSONObject mark = a.home.optJSONObject("handoff");
        JSONObject[] jump = mark != null && !mark.optString("created").equals(a.pocket.seenHandoff)
                ? a.indexed(mark.optString("identity")) : null;
        JSONObject[] previous = a.indexed(a.pocket.last);
        if (jump != null && jump[1].optBoolean("invalid")) jump = null;
        if (previous != null && previous[1].optBoolean("invalid")) previous = null;
        for (JSONObject[] z : a.interactive) {
            JSONObject t = z[1];
            if (t.optBoolean("invalid")) continue;
            if (rank(t) < 9) worklist.add(z);
        }
        Collections.sort(worklist, (x, y) -> {
            int r = Integer.compare(rank(x[1]), rank(y[1]));
            if (r != 0) return r;
            return Long.compare(work(x[1]).optLong("deadline", Long.MAX_VALUE),
                    work(y[1]).optLong("deadline", Long.MAX_VALUE));
        });
        if (only && worklist.isEmpty()) only = false;
        JSONObject[] urgent = worklist.isEmpty() ? null : worklist.get(0);
        boolean normal = a.filter == 0 && a.sessionSearch.isEmpty() && !only;
        JSONObject[] other = normal ? (jump != null ? jump : previous) : null;
        if (other == urgent && jump == null) other = null;
        String sig = a.offline + "|" + only + "|" + worklist.size() + "|"
                + (urgent == null ? "" : urgent[1].toString() + left(work(urgent[1]))) + "|"
                + (other == null ? "" : other[1].toString() + draft(other[1])) + "|"
                + (jump != null ? mark : "");
        if (sig.equals(signature)) return;
        signature = sig;
        host.removeAllViews();

        if (urgent != null) {
            JSONObject t = urgent[1], w = work(t);
            String title = category(t);
            String detail = t.optString("title");
            if (approval(t)) {
                String s = w.optString("review");
                int idx = s.indexOf("\n\n");
                detail = idx < 0 ? detail : s.substring(idx + 2).split("\n", 2)[0];
            }
            LinearLayout zone = a.pad(a.col(), 14, 12);
            zone.setBackground(SurfaceCraft.card(Tokens.SHELL_WARN_BG, Tokens.SHELL_WARN, Tokens.SHELL_RIM_HIGHLIGHT, a.dp(Tokens.RADIUS_MD)));
            LinearLayout head = a.row();
            String time = left(w);
            TextView titleTv = a.trim(a.text(title + (time.isEmpty() ? "" : "   " + time), 15, Tokens.SHELL_WARN, true), 1);
            Presence.applyTabularNums(titleTv);
            a.stretch(head, titleTv);

            LinearLayout allBtn = a.pad(a.row(), 8, 10);
            allBtn.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            allBtn.setGravity(Gravity.CENTER_VERTICAL);
            TextView allTxt = a.text(only ? "显示全部" : "待处理  " + worklist.size(), 13, Tokens.SHELL_WARN, true);
            Presence.applyTabularNums(allTxt);
            allBtn.addView(allTxt);
            if (!only) {
                a.space(allBtn, 4);
                allBtn.addView(a.icon("chevron_right", Tokens.SHELL_WARN), a.dp(14), a.dp(14));
            }
            allBtn.setOnClickListener(v -> { only = !only; a.filter = 0; a.sessionSearch = ""; a.render(); });
            head.addView(allBtn);
            zone.addView(head, W, H);
            zone.addView(a.trim(a.text(t.optString("agent") + "  /  " + urgent[0].optString("name") + "  ·  " + detail, 14, Tokens.SHELL_INK, false), 1));
            a.gap(zone, 4);
            // P0-03: Tap ONLY opens session context — NEVER auto-sends/auto-approves!
            zone.setOnClickListener(v -> a.openChat(urgent[0], t));
            host.addView(zone, W, H);
            a.gap(host, 8);
        }
        if (other != null) {
            JSONObject[] target = other;
            boolean fromPC = jump != null;
            String text = fromPC ? mark.optString("summary") : target[1].optString("title");
            LinearLayout row = a.pad(a.row(), 4, 8);
            row.addView(a.icon(fromPC ? "link" : "book", Tokens.SHELL_INFO), a.dp(18), a.dp(18));
            a.space(row, 8);
            row.addView(a.text(fromPC ? "电脑交接" : "继续阅读", 13, Tokens.SHELL_INFO, true));
            a.space(row, 9);
            a.stretch(row, a.trim(a.text(text, 14, Tokens.SHELL_INK, false), 1));
            row.addView(a.icon("chevron_right", Tokens.SHELL_MUTED), a.dp(17), a.dp(17));
            row.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
            a.action(row, () -> {
                if (fromPC) desktop = mark;
                a.openChat(target[0], target[1]);
            }, Tokens.SHELL_BG, 9);
            host.addView(row, W, H);
            a.gap(host, 4);
        }
    }

    private void renderV2AttentionCard(AttentionStore.Item item, long nowMono) {
        FleetStore.MachineRuntime m = a.fleet.getMachine(item.key.machineId);
        String alias = m != null ? m.alias : "未知主机";
        String os = m != null ? m.os : "";
        String fpShort = PairUri.shortFingerprint(item.key.machineId, a.fleet.allFingerprints());
        boolean isApproval = "approval".equals(item.kind);
        int bgColor = item.isHighRisk() ? Tokens.SHELL_DANGER_BG : Tokens.SHELL_WARN_BG;
        int accentColor = item.isHighRisk() ? Tokens.SHELL_DANGER : Tokens.SHELL_WARN;

        LinearLayout card = a.pad(a.col(), 14, 12);
        card.setBackground(SurfaceCraft.card(bgColor, accentColor, Tokens.SHELL_RIM_HIGHLIGHT, a.dp(Tokens.RADIUS_MD)));

        LinearLayout meta = a.row();
        meta.addView(a.icon(Presence.osIcon(os), accentColor), a.dp(16), a.dp(16));
        a.space(meta, 6);
        TextView machineLabel = a.trim(a.text(alias + "  ·  #" + fpShort, 12, accentColor, true), 1);
        Presence.applyTabularNums(machineLabel);
        a.stretch(meta, machineLabel);
        if (isApproval) {
            String cd = Signer.MonotonicClock.formatCountdown(item.remainingMs(nowMono));
            TextView timerTv = a.text((item.isHighRisk() ? "高危 · " : "") + cd, 12, accentColor, true);
            Presence.applyTabularNums(timerTv);
            meta.addView(timerTv);
        } else {
            meta.addView(a.icon("question_circle", accentColor), a.dp(14), a.dp(14));
            a.space(meta, 4);
            meta.addView(a.text("回执待核对", 12, accentColor, true));
        }
        card.addView(meta, W, H);
        a.gap(card, 6);

        Presence.AgentKind kind = Presence.AgentKind.from(item.key.agent);
        card.addView(a.trim(a.text(kind.displayName + "  /  " + item.title, 15, Tokens.SHELL_INK, true), 2), W, H);
        if (!item.commandPreview.isEmpty()) {
            a.gap(card, 4);
            TextView cmd = a.trim(a.text(item.commandPreview, 13, Tokens.SHELL_MUTED, false), 2);
            cmd.setTypeface(Typeface.MONOSPACE);
            card.addView(cmd, W, H);
        }
        card.setMinimumHeight(a.dp(Tokens.TOUCH_MIN_DP));
        card.setContentDescription(alias + " " + fpShort + " " + item.title);
        card.setOnClickListener(v -> {
            if (isApproval) {
                showV2ApprovalDialog(item, alias, os, fpShort);
            } else {
                a.reconcileV2Receipt(item.key.machineId, item.key.eventId);
            }
        });
        host.addView(card, W, H);
        a.gap(host, 8);
    }

    // Explicit dual-phone approval confirmation dialog with machine provenance, monotonic countdown,
    // and WCAG 2.5.2 HoldApproveButton for high-risk commands (P0-08).
    void showV2ApprovalDialog(AttentionStore.Item item, String alias, String os, String fpShort) {
        LinearLayout body = a.pad(a.col(), 20, 16);
        body.setBackgroundColor(Tokens.SHELL_SURFACE);

        LinearLayout prov = a.row();
        prov.addView(a.icon(Presence.osIcon(os), Tokens.SHELL_WARN), a.dp(18), a.dp(18));
        a.space(prov, 8);
        TextView provTv = a.text(alias + "  ·  指纹 #" + fpShort + "  (" + Presence.osLabel(os) + ")", 13, Tokens.SHELL_WARN, true);
        Presence.applyTabularNums(provTv);
        prov.addView(provTv);
        body.addView(prov, W, H);
        a.gap(body, 8);

        TextView countdownTv = a.text("", 13, Tokens.SHELL_MUTED, true);
        Presence.applyTabularNums(countdownTv);
        body.addView(countdownTv, W, H);
        a.gap(body, 10);

        if (!item.cwd.isEmpty()) {
            body.addView(a.text("目录：" + item.cwd, 12, Tokens.SHELL_MUTED, false), W, H);
            a.gap(body, 6);
        }
        TextView cmdView = a.pad(a.text(item.commandPreview.isEmpty() ? item.title : item.commandPreview,
                14, Tokens.SHELL_INK, false), 12, 12);
        cmdView.setTypeface(Typeface.MONOSPACE);
        cmdView.setTextIsSelectable(true);
        cmdView.setBackground(SurfaceCraft.card(Tokens.SHELL_BG, Tokens.SHELL_EDGE, Tokens.SHELL_RIM_HIGHLIGHT, a.dp(Tokens.RADIUS_SM)));
        ScrollView sc = new ScrollView(a);
        sc.addView(cmdView, W, H);
        body.addView(sc, new LinearLayout.LayoutParams(W, a.dp(160)));
        a.gap(body, 14);

        LinearLayout actions = a.row();
        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle(item.isHighRisk() ? "高危命令审批（按住满 0.8s 松开确认）" : "审批确认")
                .setView(body)
                .setCancelable(true)
                .create();

        TextView denyBtn = a.button("拒绝", false, () -> {
            dialog.dismiss();
            a.submitV2ApprovalDecision(item, "deny");
        });
        a.stretch(actions, denyBtn);
        a.space(actions, 10);

        final HoldApproveButton holdBtn;
        final TextView normalApproveBtn;
        if (item.isHighRisk()) {
            normalApproveBtn = null;
            holdBtn = new HoldApproveButton(a);
            holdBtn.bind(item.key.eventId, item.contentVersion, item.remainingMs(SystemClock.elapsedRealtime()),
                    new HoldApproveButton.CommitListener() {
                        @Override public boolean canCommitNow(String approvalId, String contentVersion) {
                            return item.key.eventId.equals(approvalId)
                                    && item.contentVersion.equals(contentVersion)
                                    && item.remainingMs(SystemClock.elapsedRealtime()) > 0L;
                        }
                        @Override public void onCommitted(String approvalId, String contentVersion) {
                            a.submitV2ApprovalDecision(item, "approve");
                            a.main.postDelayed(() -> {
                                if (dialog.isShowing()) dialog.dismiss();
                            }, 300L);
                        }
                    });
            actions.addView(holdBtn, new LinearLayout.LayoutParams(0, a.dp(Tokens.TOUCH_MIN_DP), 1.35f));
        } else {
            holdBtn = null;
            normalApproveBtn = a.button("允许一次（待回执）", true, () -> {
                if (item.remainingMs(SystemClock.elapsedRealtime()) <= 0L) {
                    a.toast("审批已到期");
                    return;
                }
                dialog.dismiss();
                a.submitV2ApprovalDecision(item, "approve");
            });
            a.stretch(actions, normalApproveBtn);
        }
        body.addView(actions, W, H);

        Handler tickHandler = new Handler(Looper.getMainLooper());
        Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                long rem = item.remainingMs(SystemClock.elapsedRealtime());
                if (rem <= 0L) {
                    countdownTv.setText("审批已超时，已禁用提交");
                    countdownTv.setTextColor(Tokens.SHELL_DANGER);
                    denyBtn.setEnabled(false);
                    if (normalApproveBtn != null) normalApproveBtn.setEnabled(false);
                    if (holdBtn != null) {
                        holdBtn.cancelHold();
                        holdBtn.setEnabled(false);
                    }
                    return;
                }
                countdownTv.setText("剩余有效时间：" + Signer.MonotonicClock.formatCountdown(rem)
                        + "  ·  版本 " + item.contentVersion);
                tickHandler.postDelayed(this, 500L);
            }
        };
        dialog.setOnDismissListener(d -> {
            tickHandler.removeCallbacks(ticker);
            if (holdBtn != null) holdBtn.cancelHold();
        });
        dialog.show();
        ticker.run();
    }
}
