package studio.prism.deck;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Stable-ID block store for Pure Native ListView incremental rendering (P0-05, MASTER_BLUEPRINT_V2 §1.1).
// Finalized (closed=true) blocks are frozen immutable; only active streaming tail blocks mutate in place.
// Bounded in-memory live window prevents OOM on 30k-message sessions.
public final class BlockStore {
    public static final int MAX_LIVE_BLOCKS = 400;

    public static final class Block {
        public final long stableId;
        public final String blockId;
        public final String itemId;
        public final String turnId;
        public final String role;            // user | assistant | tool | system | plan | artifact
        public final String injectionSource; // user | system | hook | skill | plugin | unknown
        public final String kind;            // markdown | code | tool_call | tool_result | diff | plan | artifact_ref | notice
        public final String toolName;
        public final String toolCallId;
        public final boolean toolSuccess;
        public final Integer exitCode;
        public final long tsMs;

        private boolean closed;
        private String text;
        private int revision;

        public Block(long stableId, String blockId, String itemId, String turnId, String role,
                     String injectionSource, String kind, boolean closed, String text,
                     String toolName, String toolCallId, boolean toolSuccess, Integer exitCode, long tsMs) {
            this.stableId = stableId;
            this.blockId = blockId;
            this.itemId = itemId;
            this.turnId = turnId == null ? "" : turnId;
            this.role = role == null ? "assistant" : role;
            this.injectionSource = injectionSource == null ? "unknown" : injectionSource;
            this.kind = kind == null ? "markdown" : kind;
            this.closed = closed;
            this.text = text == null ? "" : text;
            this.toolName = toolName == null ? "" : toolName;
            this.toolCallId = toolCallId == null ? "" : toolCallId;
            this.toolSuccess = toolSuccess;
            this.exitCode = exitCode;
            this.tsMs = tsMs;
            this.revision = 1;
        }

        public boolean isClosed() { return closed; }
        public String text() { return text; }
        public int revision() { return revision; }

        boolean appendDelta(String delta) {
            if (closed || delta == null || delta.isEmpty()) return false;
            this.text = this.text + delta;
            this.revision++;
            return true;
        }

        void freeze(String finalText) {
            if (finalText != null) this.text = finalText;
            this.closed = true;
            this.revision++;
        }
    }

    private final ArrayList<Block> blocks = new ArrayList<>();
    private final Map<String, Block> byBlockId = new HashMap<>();
    private long nextStableId = 1L;
    private long version = 0L;
    private String historyTailOffset = "0";
    private boolean hasEarlierHistory = false;

    public synchronized int size() { return blocks.size(); }
    public synchronized long version() { return version; }
    public synchronized String historyTailOffset() { return historyTailOffset; }
    public synchronized boolean hasEarlierHistory() { return hasEarlierHistory; }

    public synchronized Block get(int index) { return blocks.get(index); }
    public synchronized Block findByBlockId(String blockId) { return byBlockId.get(blockId); }

    public synchronized List<Block> snapshotList() {
        return Collections.unmodifiableList(new ArrayList<>(blocks));
    }

    public synchronized void resetFromSnapshot(List<Block> incoming, String tailOffset, boolean hasEarlier) {
        blocks.clear();
        byBlockId.clear();
        this.historyTailOffset = tailOffset == null ? "0" : tailOffset;
        this.hasEarlierHistory = hasEarlier;
        if (incoming != null) {
            for (Block b : incoming) {
                Block assigned = b.stableId > 0 ? b : cloneWithId(b, nextStableId++);
                if (assigned.stableId >= nextStableId) nextStableId = assigned.stableId + 1;
                blocks.add(assigned);
                byBlockId.put(assigned.blockId, assigned);
            }
        }
        trimHeadIfNeeded();
        version++;
    }

    // Streaming delta for active tail block (creates open tail block if absent).
    // Returns true if mutated, false if target block is already frozen.
    public synchronized boolean applyDelta(String itemId, String attemptId, int blockIndex,
                                           String textDelta, long tsMs) {
        if (textDelta == null || textDelta.isEmpty()) return false;
        String bid = makeBlockId(itemId, attemptId, blockIndex);
        Block existing = byBlockId.get(bid);
        if (existing != null) {
            if (existing.isClosed()) return false; // Frozen blocks NEVER mutate!
            boolean changed = existing.appendDelta(textDelta);
            if (changed) version++;
            return changed;
        }
        Block created = new Block(nextStableId++, bid, itemId, "", "assistant", "unknown",
                "markdown", false, textDelta, "", "", true, null, tsMs);
        blocks.add(created);
        byBlockId.put(bid, created);
        trimHeadIfNeeded();
        version++;
        return true;
    }

    // Commit/finalize a block (marks closed=true so it freezes forever).
    public synchronized void commitBlock(Block incoming) {
        Block existing = byBlockId.get(incoming.blockId);
        if (existing != null) {
            existing.freeze(incoming.text());
            version++;
            return;
        }
        Block assigned = incoming.stableId > 0 ? incoming : cloneWithId(incoming, nextStableId++);
        if (assigned.stableId >= nextStableId) nextStableId = assigned.stableId + 1;
        blocks.add(assigned);
        byBlockId.put(assigned.blockId, assigned);
        trimHeadIfNeeded();
        version++;
    }

    // Prepend older byte-offset history page; returns number of newly prepended blocks for 0px ScrollAnchor adjustment.
    public synchronized int prependHistory(List<Block> older, String nextBeforeOffset, boolean hasMore) {
        this.historyTailOffset = nextBeforeOffset == null ? "0" : nextBeforeOffset;
        this.hasEarlierHistory = hasMore;
        if (older == null || older.isEmpty()) return 0;
        ArrayList<Block> unique = new ArrayList<>(older.size());
        for (Block b : older) {
            if (byBlockId.containsKey(b.blockId)) continue;
            Block assigned = b.stableId > 0 ? b : cloneWithId(b, nextStableId++);
            if (assigned.stableId >= nextStableId) nextStableId = assigned.stableId + 1;
            unique.add(assigned);
            byBlockId.put(assigned.blockId, assigned);
        }
        if (unique.isEmpty()) return 0;
        blocks.addAll(0, unique);
        // If memory cap exceeded while reading older history, trim tail rather than disrupting prepended viewport.
        if (blocks.size() > MAX_LIVE_BLOCKS) {
            int drop = blocks.size() - MAX_LIVE_BLOCKS;
            for (int i = blocks.size() - drop; i < blocks.size(); i++) {
                byBlockId.remove(blocks.get(i).blockId);
            }
            blocks.subList(blocks.size() - drop, blocks.size()).clear();
        }
        version++;
        return unique.size();
    }

    private void trimHeadIfNeeded() {
        if (blocks.size() <= MAX_LIVE_BLOCKS) return;
        int drop = blocks.size() - MAX_LIVE_BLOCKS;
        for (int i = 0; i < drop; i++) {
            byBlockId.remove(blocks.get(i).blockId);
        }
        blocks.subList(0, drop).clear();
        hasEarlierHistory = true;
    }

    public static String makeBlockId(String itemId, String attemptId, int blockIndex) {
        String it = itemId == null ? "item" : itemId;
        String att = (attemptId == null || attemptId.isEmpty()) ? "0" : attemptId;
        return it + ":" + att + ":" + blockIndex;
    }

    private static Block cloneWithId(Block b, long id) {
        return new Block(id, b.blockId, b.itemId, b.turnId, b.role, b.injectionSource, b.kind,
                b.isClosed(), b.text(), b.toolName, b.toolCallId, b.toolSuccess, b.exitCode, b.tsMs);
    }
}
