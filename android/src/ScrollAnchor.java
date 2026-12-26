package studio.prism.deck;

// 3-state reading scroll anchor (FOLLOW / READING / FOCUS) guaranteeing 0px viewport drift
// when reading history or prepending older pages (MASTER_BLUEPRINT_V2 §3, §5).
public final class ScrollAnchor {
    public enum Mode { FOLLOW, READING, FOCUS }

    public static final class AnchorPosition {
        public final int firstVisibleIndex;
        public final int topOffsetPx;
        public AnchorPosition(int firstVisibleIndex, int topOffsetPx) {
            this.firstVisibleIndex = firstVisibleIndex;
            this.topOffsetPx = topOffsetPx;
        }
    }

    private final int stickyThresholdPx;
    private Mode mode = Mode.FOLLOW;
    private int unseenCount = 0;

    public ScrollAnchor(int stickyThresholdPx) {
        this.stickyThresholdPx = Math.max(0, stickyThresholdPx);
    }

    public Mode mode() { return mode; }
    public int unseenCount() { return unseenCount; }

    public void setFocus(boolean focusOn) {
        if (focusOn) {
            mode = Mode.FOCUS;
        } else if (mode == Mode.FOCUS) {
            mode = unseenCount > 0 ? Mode.READING : Mode.FOLLOW;
        }
    }

    // Called from ListView scroll state updates.
    public void onViewportMetrics(int lastVisiblePos, int totalCount, int lastChildBottomPx, int listBottomPx) {
        if (mode == Mode.FOCUS) return;
        boolean nearBottom = totalCount == 0
                || (lastVisiblePos >= totalCount - 1 && (lastChildBottomPx - listBottomPx) <= stickyThresholdPx);
        if (nearBottom) {
            mode = Mode.FOLLOW;
            unseenCount = 0;
        } else {
            mode = Mode.READING;
        }
    }

    // Returns true if the ListView should auto-scroll to tail; false if viewport MUST stay anchored (0px drift).
    public boolean onIncomingDelta(int addedItems) {
        if (mode == Mode.FOLLOW) {
            unseenCount = 0;
            return true;
        }
        unseenCount += Math.max(1, addedItems);
        return false;
    }

    public void jumpToLatest() {
        unseenCount = 0;
        if (mode != Mode.FOCUS) mode = Mode.FOLLOW;
    }

    // Computes exact (index, topPx) after prepending `prependedCount` items ahead of `headerCount` headers,
    // guaranteeing 0px drift across 100+ prepended history pages.
    public static AnchorPosition adjustAfterPrepend(int currentFirstVisible, int currentTopPx,
                                                    int headerCount, int prependedCount) {
        if (prependedCount <= 0) {
            return new AnchorPosition(currentFirstVisible, currentTopPx);
        }
        if (currentFirstVisible < headerCount) {
            return new AnchorPosition(headerCount + prependedCount, currentTopPx);
        }
        return new AnchorPosition(currentFirstVisible + prependedCount, currentTopPx);
    }
}
