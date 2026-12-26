package studio.prism.deck;

// Immutable 5-state Composer CTA snapshot (MASTER_BLUEPRINT_V21_NATIVE_ART.md §3).
// Locks action & version on ACTION_DOWN and re-verifies capabilities/version on ACTION_UP.
public final class ComposerCta {
    public enum Action {
        SEND("send", "发送", "arrow_up"),
        STEER("steer", "转向", "send_plane"),
        QUEUE("queue", "排队", "tray"),
        INTERRUPT("interrupt", "中断", "stop"),
        BLOCKED("blocked", "只读", "eye_readonly");

        public final String wire;
        public final String label;
        public final String iconName;

        Action(String wire, String label, String iconName) {
            this.wire = wire;
            this.label = label;
            this.iconName = iconName;
        }
    }

    public static final class Snapshot {
        public final Action action;
        public final long version;
        public final String sessionKey;
        public final boolean permitted;

        public Snapshot(Action action, long version, String sessionKey, boolean permitted) {
            this.action = action == null ? Action.BLOCKED : action;
            this.version = version;
            this.sessionKey = sessionKey == null ? "" : sessionKey;
            this.permitted = permitted && this.action != Action.BLOCKED;
        }
    }

    private Snapshot current = new Snapshot(Action.BLOCKED, 0L, "", false);
    private Snapshot lockedOnDown = null;

    public synchronized void update(Action action, long version, String sessionKey, boolean permitted) {
        current = new Snapshot(action, version, sessionKey, permitted);
    }

    public synchronized Snapshot current() { return current; }

    public synchronized boolean lockOnDown() {
        if (!current.permitted) {
            lockedOnDown = null;
            return false;
        }
        lockedOnDown = current;
        return true;
    }

    public synchronized void cancel() {
        lockedOnDown = null;
    }

    // Re-verifies exact action, version, sessionKey, and live permission on ACTION_UP.
    public synchronized Action commitOnUp() {
        Snapshot down = lockedOnDown;
        lockedOnDown = null;
        if (down == null || !down.permitted) return null;
        if (!current.permitted) return null;
        if (down.action != current.action || down.version != current.version
                || !down.sessionKey.equals(current.sessionKey)) {
            return null;
        }
        return down.action;
    }
}
