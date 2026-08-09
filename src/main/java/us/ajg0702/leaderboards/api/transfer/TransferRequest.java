package us.ajg0702.leaderboards.api.transfer;

import java.util.Objects;
import java.util.UUID;

/** Immutable input for a player-data transfer. */
public final class TransferRequest {
    private final UUID sourceId;
    private final UUID targetId;
    private final MergePolicy mergePolicy;
    private final String targetName;
    private final String targetDisplayName;

    private TransferRequest(Builder builder) {
        sourceId = Objects.requireNonNull(builder.sourceId, "sourceId");
        targetId = Objects.requireNonNull(builder.targetId, "targetId");
        mergePolicy = Objects.requireNonNull(builder.mergePolicy, "mergePolicy");
        if(sourceId.equals(targetId)) {
            throw new IllegalArgumentException("Source and target UUIDs must be different");
        }
        targetName = emptyToNull(builder.targetName);
        targetDisplayName = emptyToNull(builder.targetDisplayName);
    }

    public static Builder builder(UUID sourceId, UUID targetId) {
        return new Builder(sourceId, targetId);
    }

    public UUID getSourceId() {
        return sourceId;
    }

    public UUID getTargetId() {
        return targetId;
    }

    public MergePolicy getMergePolicy() {
        return mergePolicy;
    }

    public String getTargetName() {
        return targetName;
    }

    public String getTargetDisplayName() {
        return targetDisplayName;
    }

    private static String emptyToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value;
    }

    public static final class Builder {
        private final UUID sourceId;
        private final UUID targetId;
        private MergePolicy mergePolicy = MergePolicy.REJECT_IF_TARGET_EXISTS;
        private String targetName;
        private String targetDisplayName;

        private Builder(UUID sourceId, UUID targetId) {
            this.sourceId = sourceId;
            this.targetId = targetId;
        }

        public Builder mergePolicy(MergePolicy mergePolicy) {
            this.mergePolicy = mergePolicy;
            return this;
        }

        /** Updates the cached player name on every transferred leaderboard row. */
        public Builder targetName(String targetName) {
            this.targetName = targetName;
            return this;
        }

        /** Updates the cached display name on every transferred leaderboard row. */
        public Builder targetDisplayName(String targetDisplayName) {
            this.targetDisplayName = targetDisplayName;
            return this;
        }

        public TransferRequest build() {
            return new TransferRequest(this);
        }
    }
}
