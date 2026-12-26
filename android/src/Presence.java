package studio.prism.deck;

import android.content.Context;
import android.widget.TextView;
import java.util.Locale;

// P0-03 & P0-07 Orthogonal 3-axis honest state taxonomy & explicit lowercase agent enum.
// - Canonical markId via Marks.canonical() (zero legacy character/asset shortcut fields).
// - Unknown OS maps strictly to "os_unknown" (NEVER falls back to Windows!).
// - Transport & Control axes NEVER use green (green reserved strictly for corroborated EXECUTED receipts).
public final class Presence {
    private Presence() {}

    public enum AgentKind {
        CODEX("codex", "Codex", "codex", false),
        ANTIGRAVITY("antigravity", "Antigravity", "antigravity", false),
        DSH("dsh", "DSH", "dsh", false),
        SYSTEM("system", "System", "unknown", true),
        UNKNOWN("unknown", "未知引擎", "unknown", true);

        public final String wire;
        public final String displayName;
        public final String markId;
        public final boolean forcedReadOnly;

        AgentKind(String wire, String displayName, String markId, boolean forcedReadOnly) {
            this.wire = wire;
            this.displayName = displayName;
            this.markId = markId;
            this.forcedReadOnly = forcedReadOnly;
        }

        // Explicit lowercase enum mapping (P0-06): unknown agent ALWAYS degrades to read-only.
        public static AgentKind from(String raw) {
            if (raw == null) return UNKNOWN;
            String s = raw.trim().toLowerCase(Locale.ROOT);
            switch (s) {
                case "codex":
                case "cd": return CODEX;
                case "antigravity":
                case "ag":
                case "anti": return ANTIGRAVITY;
                case "dsh":
                case "ds": return DSH;
                case "system": return SYSTEM;
                default: return UNKNOWN;
            }
        }
    }

    // Axis 1: Transport reachability (P0-07: blue bridge for confirmed live, NEVER green!)
    public enum TransportState {
        DISCOVERED("discovered", "已发现", "dashed_ring", Tokens.SHELL_MUTED),
        OFFLINE("offline", "离线", "bridge_offline", Tokens.SHELL_MUTED),
        FROZEN("frozen", "已冻结", "bridge_frozen", Tokens.SHELL_DANGER),
        LIVE_CONNECTED("live-connected", "实时连接", "bridge_live", Tokens.SHELL_INFO);

        public final String wire;
        public final String label;
        public final String icon;
        public final int color;
        TransportState(String wire, String label, String icon, int color) {
            this.wire = wire; this.label = label; this.icon = icon; this.color = color;
        }
        public static TransportState from(String s) {
            if ("live-connected".equals(s)) return LIVE_CONNECTED;
            if ("frozen".equals(s) || "revoked".equals(s)) return FROZEN;
            if ("discovered".equals(s)) return DISCOVERED;
            return OFFLINE;
        }
    }

    // Axis 2: Agent control capability (P0-07: blue pen for write control, NEVER green!)
    public enum AgentControlState {
        DISCOVERED("discovered", "已发现", "dashed_ring", Tokens.SHELL_MUTED),
        HISTORY_ONLY("history-only", "仅历史只读", "eye_readonly", Tokens.SHELL_MUTED),
        HOOK_PENDING("hook-pending", "等待 Hook", "hook", Tokens.SHELL_WARN),
        LIVE_CONNECTED("live-connected", "可实时写控", "pen_control", Tokens.SHELL_INFO);

        public final String wire;
        public final String label;
        public final String icon;
        public final int color;
        AgentControlState(String wire, String label, String icon, int color) {
            this.wire = wire; this.label = label; this.icon = icon; this.color = color;
        }
        public static AgentControlState from(String s) {
            if ("live-connected".equals(s)) return LIVE_CONNECTED;
            if ("hook-pending".equals(s)) return HOOK_PENDING;
            if ("discovered".equals(s)) return DISCOVERED;
            return HISTORY_ONLY;
        }
    }

    // Axis 3: Command receipt state (P0-07: unique icon per state; green ONLY on verified EXECUTED!)
    public enum ReceiptState {
        PENDING_SEND("pending_send", "待投递", "dashed_ring", Tokens.SHELL_MUTED),
        COMMAND_SENT("command-sent", "待回执", "send_plane", Tokens.SHELL_INFO),
        ACCEPTED("accepted", "已受理", "tray", Tokens.SHELL_WARN),
        INTERRUPTED("interrupted", "已中断", "broken_arc", Tokens.SHELL_WARN),
        EXECUTED("executed", "已举证执行", "check_circle", Tokens.SHELL_SUCCESS),
        REJECTED("rejected", "已拒绝", "cross_circle", Tokens.SHELL_DANGER),
        FAILED("failed", "执行失败", "alert", Tokens.SHELL_DANGER),
        UNKNOWN("unknown", "回执待核对", "question_circle", Tokens.SHELL_WARN);

        public final String wire;
        public final String label;
        public final String icon;
        public final int color;
        ReceiptState(String wire, String label, String icon, int color) {
            this.wire = wire; this.label = label; this.icon = icon; this.color = color;
        }
        public static ReceiptState from(String s) {
            if (s == null) return UNKNOWN;
            switch (s) {
                case "pending_send": return PENDING_SEND;
                case "command-sent": return COMMAND_SENT;
                case "accepted": return ACCEPTED;
                case "interrupted": return INTERRUPTED;
                case "executed": return EXECUTED;
                case "rejected": return REJECTED;
                case "failed": return FAILED;
                default: return UNKNOWN;
            }
        }
    }

    // Honest evidence verification (P0-04 & P0-07):
    // queued / approval_recorded / hook_claimed / agent_accepted / turn_started NEVER render as green executed!
    public static ReceiptState effectiveReceiptState(String rawState, String evidenceType, String turnId, String sourceEventId) {
        ReceiptState st = ReceiptState.from(rawState);
        if (st == ReceiptState.EXECUTED) {
            if ("turn_interrupted".equals(evidenceType)) {
                return ReceiptState.INTERRUPTED;
            }
            boolean hasExecutionEvidence = "turn_completed".equals(evidenceType)
                    || "tool_exited".equals(evidenceType)
                    || "artifact_written".equals(evidenceType);
            boolean hasCorrelation = turnId != null && !turnId.isEmpty()
                    && sourceEventId != null && !sourceEventId.isEmpty();
            if (!hasExecutionEvidence || !hasCorrelation) {
                return ReceiptState.ACCEPTED;
            }
        }
        return st;
    }

    public static String evidenceLabel(String evidenceType) {
        if (evidenceType == null) return "";
        switch (evidenceType) {
            case "transport_ack": return "网关已收";
            case "agent_accepted": return "引擎已受理";
            case "turn_started": return "轮次已启动";
            case "queued": return "已排队（未执行）";
            case "hook_claimed": return "Hook 已领取（未确认执行）";
            case "approval_recorded": return "审批已记录（待引擎执行）";
            case "turn_completed": return "轮次已完成";
            case "turn_interrupted": return "轮次已中断";
            case "tool_exited": return "工具已退出";
            case "artifact_written": return "成果已写入";
            case "rejected": return "已拒绝";
            case "failed": return "执行失败";
            default: return "";
        }
    }

    // P0-01: Neutral unknown OS fallback ("os_unknown"), NEVER defaults unknown OS to Windows!
    public static String osIcon(String os) {
        if (os == null) return "os_unknown";
        String k = os.trim().toLowerCase(Locale.ROOT);
        if ("win".equals(k) || "windows".equals(k)) return "os_win";
        if ("mac".equals(k) || "macos".equals(k) || "darwin".equals(k)) return "os_mac";
        if ("lin".equals(k) || "linux".equals(k)) return "os_lin";
        if ("android".equals(k)) return "os_android";
        return "os_unknown";
    }

    public static String osLabel(String os) {
        if (os == null) return "未知系统";
        String k = os.trim().toLowerCase(Locale.ROOT);
        if ("win".equals(k) || "windows".equals(k)) return "Windows";
        if ("mac".equals(k) || "macos".equals(k) || "darwin".equals(k)) return "macOS";
        if ("lin".equals(k) || "linux".equals(k)) return "Linux";
        if ("android".equals(k)) return "Android";
        return "未知系统";
    }

    public static void applyTabularNums(TextView tv) {
        if (tv != null) tv.setFontFeatureSettings("tnum");
    }

    public static boolean isReducedMotion(Context ctx) {
        return MotionPolicy.isReducedMotion(ctx);
    }
}
