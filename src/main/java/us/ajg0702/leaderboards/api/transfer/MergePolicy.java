package us.ajg0702.leaderboards.api.transfer;

/**
 * Controls how a transfer behaves when the destination UUID already has data.
 */
public enum MergePolicy {
    /** Abort the entire transfer without changing any data. */
    REJECT_IF_TARGET_EXISTS,

    /** Keep the source row/value when both players have data. */
    SOURCE_WINS,

    /** Keep the destination row/value when both players have data. */
    TARGET_WINS,

    /**
     * Add leaderboard scores together. String extras cannot be added, so the
     * destination value wins when the same extra exists for both players. Timed
     * scores are added when both rows belong to the same reset window. If their
     * timestamps differ, only the newer row contributes to the current window.
     */
    SUM_SCORES
}
