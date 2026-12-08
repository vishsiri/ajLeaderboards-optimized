package us.ajg0702.leaderboards.api.transfer;

import us.ajg0702.leaderboards.boards.TimedType;
import us.ajg0702.leaderboards.cache.helpers.DbRow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Immutable, portable backup of every ajLeaderboards value owned by one UUID. */
public final class TransferSnapshot {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    private final int schemaVersion;
    private final UUID playerId;
    private final long createdAt;
    private final Map<String, BoardData> boards;
    private final Map<String, String> extras;

    TransferSnapshot(UUID playerId, Map<String, BoardData> boards, Map<String, String> extras) {
        this.schemaVersion = CURRENT_SCHEMA_VERSION;
        this.playerId = playerId;
        this.createdAt = System.currentTimeMillis();
        this.boards = Collections.unmodifiableMap(new LinkedHashMap<>(boards));
        this.extras = Collections.unmodifiableMap(new LinkedHashMap<>(extras));
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public UUID getPlayerId() {
        return playerId;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    public Map<String, BoardData> getBoards() {
        return boards;
    }

    public Map<String, String> getExtras() {
        return extras;
    }

    public boolean isEmpty() {
        return boards.isEmpty() && extras.isEmpty();
    }

    /** Serializable copy of one leaderboard row without a live database object. */
    public static final class BoardData {
        private final double value;
        private final Map<String, Double> deltas;
        private final Map<String, Double> lastTotals;
        private final Map<String, Long> timestamps;
        private final String name;
        private final String prefix;
        private final String suffix;
        private final String displayName;

        private BoardData(DbRow row) {
            this.value = row.getValue();
            this.deltas = doubleMap(row.getDeltas());
            this.lastTotals = doubleMap(row.getLastTotals());
            this.timestamps = longMap(row.getTimestamps());
            this.name = row.getNamecache();
            this.prefix = row.getPrefixcache();
            this.suffix = row.getSuffixcache();
            this.displayName = row.getDisplaynamecache();
        }

        static BoardData from(DbRow row) {
            return new BoardData(row);
        }

        public double getValue() {
            return value;
        }

        public Map<String, Double> getDeltas() {
            return deltas;
        }

        public Map<String, Double> getLastTotals() {
            return lastTotals;
        }

        public Map<String, Long> getTimestamps() {
            return timestamps;
        }

        public String getName() {
            return name;
        }

        public String getPrefix() {
            return prefix;
        }

        public String getSuffix() {
            return suffix;
        }

        public String getDisplayName() {
            return displayName;
        }

        private static Map<String, Double> doubleMap(Map<TimedType, Double> source) {
            Map<String, Double> output = new LinkedHashMap<>();
            for (Map.Entry<TimedType, Double> entry : source.entrySet()) {
                output.put(entry.getKey().lowerName(), entry.getValue());
            }
            return Collections.unmodifiableMap(output);
        }

        private static Map<String, Long> longMap(Map<TimedType, Long> source) {
            Map<String, Long> output = new LinkedHashMap<>();
            for (Map.Entry<TimedType, Long> entry : source.entrySet()) {
                output.put(entry.getKey().lowerName(), entry.getValue());
            }
            return Collections.unmodifiableMap(output);
        }
    }
}
