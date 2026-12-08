package us.ajg0702.leaderboards.api.transfer;

import org.bukkit.OfflinePlayer;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.boards.TimedType;
import us.ajg0702.leaderboards.cache.CacheMethod;
import us.ajg0702.leaderboards.cache.helpers.DbRow;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Transactional API for moving all ajLeaderboards data from one UUID to another.
 *
 * <p>The synchronous method performs blocking database I/O and must not be called
 * from the server's main thread. Use {@link #transferDataAsync(TransferRequest)}
 * from commands and event handlers.</p>
 */
public final class TransferDataApi {
    private final LeaderboardPlugin plugin;
    private final CacheMethod method;
    private final String tablePrefix;
    private final Supplier<List<String>> boardSupplier;
    private final Runnable cacheInvalidator;
    private final ReentrantLock transferLock = new ReentrantLock();

    public TransferDataApi(LeaderboardPlugin plugin) {
        this(
                Objects.requireNonNull(plugin, "plugin"),
                plugin.getCache().getMethod(),
                plugin.getCache().getTablePrefix(),
                plugin.getCache()::getBoards,
                () -> plugin.getTopManager().invalidateAfterDataTransfer()
        );
    }

    TransferDataApi(CacheMethod method, String tablePrefix,
                    Supplier<List<String>> boardSupplier, Runnable cacheInvalidator) {
        this(null, method, tablePrefix, boardSupplier, cacheInvalidator);
    }

    private TransferDataApi(LeaderboardPlugin plugin, CacheMethod method, String tablePrefix,
                            Supplier<List<String>> boardSupplier, Runnable cacheInvalidator) {
        this.plugin = plugin;
        this.method = Objects.requireNonNull(method, "method");
        this.tablePrefix = Objects.requireNonNull(tablePrefix, "tablePrefix");
        this.boardSupplier = Objects.requireNonNull(boardSupplier, "boardSupplier");
        this.cacheInvalidator = Objects.requireNonNull(cacheInvalidator, "cacheInvalidator");
    }

    /**
     * Transfers data while retaining cached source identity fields when a target
     * row does not already exist. Use a {@link TransferRequest} to replace them.
     */
    public TransferResult transferData(UUID sourceId, UUID targetId, MergePolicy policy)
            throws TransferDataException {
        return transferData(TransferRequest.builder(sourceId, targetId).mergePolicy(policy).build());
    }

    /** Transfers data and writes the current target player's cached name. */
    public TransferResult transferData(OfflinePlayer source, OfflinePlayer target, MergePolicy policy)
            throws TransferDataException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        return transferData(TransferRequest.builder(source.getUniqueId(), target.getUniqueId())
                .mergePolicy(policy)
                .targetName(target.getName())
                .targetDisplayName(target.getName())
                .build());
    }

    /**
     * Moves all source rows and extras in one database transaction. A SQL failure
     * rolls the complete operation back before this method throws.
     */
    public TransferResult transferData(TransferRequest request) throws TransferDataException {
        Objects.requireNonNull(request, "request");
        transferLock.lock();
        try {
            return transferInTransaction(request);
        } finally {
            transferLock.unlock();
        }
    }

    public CompletableFuture<TransferResult> transferDataAsync(TransferRequest request) {
        if(plugin == null) {
            throw new IllegalStateException("Async transfers require a plugin-backed TransferDataApi");
        }
        CompletableFuture<TransferResult> future = new CompletableFuture<>();
        plugin.getScheduler().runTaskAsynchronously(() -> {
            try {
                future.complete(transferData(request));
            } catch(Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return future;
    }

    /**
     * Exports a point-in-time backup without changing rows or invalidating caches.
     * This performs blocking database I/O and must run away from the server thread.
     */
    public TransferSnapshot exportData(UUID playerId) throws TransferDataException {
        Objects.requireNonNull(playerId, "playerId");
        transferLock.lock();
        Connection connection = null;
        boolean originalAutoCommit = true;
        try {
            connection = method.getTransactionalConnection();
            if(connection == null) {
                throw new SQLException("Storage returned a null connection");
            }
            originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            List<String> boards = new ArrayList<>(boardSupplier.get());
            Collections.sort(boards);
            Map<String, TransferSnapshot.BoardData> rows = new LinkedHashMap<>();
            for(String board : boards) {
                DbRow row = readPlayerRow(connection, board, playerId);
                if(row != null) {
                    rows.put(board, TransferSnapshot.BoardData.from(row));
                }
            }
            TransferSnapshot snapshot = new TransferSnapshot(playerId, rows, readExtras(connection, playerId));
            connection.rollback();
            return snapshot;
        } catch(SQLException exception) {
            if(connection != null) {
                try {
                    connection.rollback();
                } catch(SQLException rollbackFailure) {
                    exception.addSuppressed(rollbackFailure);
                }
            }
            throw new TransferDataException("Unable to export ajLeaderboards data", exception);
        } finally {
            if(connection != null) {
                try {
                    connection.setAutoCommit(originalAutoCommit);
                } catch(SQLException ignored) {
                }
                try {
                    method.closeTransactionalConnection(connection);
                } catch(SQLException ignored) {
                }
            }
            transferLock.unlock();
        }
    }

    public CompletableFuture<TransferSnapshot> exportDataAsync(UUID playerId) {
        if(plugin == null) {
            throw new IllegalStateException("Async exports require a plugin-backed TransferDataApi");
        }
        CompletableFuture<TransferSnapshot> future = new CompletableFuture<>();
        plugin.getScheduler().runTaskAsynchronously(() -> {
            try {
                future.complete(exportData(playerId));
            } catch(Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return future;
    }

    private TransferResult transferInTransaction(TransferRequest request) throws TransferDataException {
        Connection connection = null;
        boolean originalAutoCommit = true;
        boolean committed = false;
        try {
            connection = method.getTransactionalConnection();
            if(connection == null) {
                throw new SQLException("Storage returned a null connection");
            }
            originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);

            List<String> boards = new ArrayList<>(boardSupplier.get());
            Collections.sort(boards);
            List<BoardRows> boardRows = new ArrayList<>();
            boolean hasSource = false;
            List<String> conflicts = new ArrayList<>();

            for(String board : boards) {
                BoardRows rows = readBoardRows(connection, board, request.getSourceId(), request.getTargetId());
                boardRows.add(rows);
                hasSource |= rows.source != null;
                if(rows.target != null) {
                    conflicts.add(board);
                }
            }

            Map<String, String> sourceExtras = readExtras(connection, request.getSourceId());
            Map<String, String> targetExtras = readExtras(connection, request.getTargetId());
            hasSource |= !sourceExtras.isEmpty();

            if(!hasSource) {
                connection.rollback();
                return new TransferResult(TransferResult.Status.NO_SOURCE_DATA,
                        0, 0, 0, 0, Collections.emptyList(), false);
            }

            boolean extrasConflict = !targetExtras.isEmpty();
            if(request.getMergePolicy() == MergePolicy.REJECT_IF_TARGET_EXISTS
                    && (!conflicts.isEmpty() || extrasConflict)) {
                connection.rollback();
                return new TransferResult(TransferResult.Status.TARGET_CONFLICT,
                        0, 0, 0, 0, conflicts, extrasConflict);
            }

            int boardsTransferred = 0;
            int boardsMerged = 0;
            for(BoardRows rows : boardRows) {
                if(rows.source == null) {
                    continue;
                }
                if(rows.target == null) {
                    boardsTransferred++;
                } else {
                    boardsMerged++;
                }
                DbRow output = mergeRows(rows.source, rows.target, request);
                replaceBoardRows(connection, rows.board, request.getSourceId(), request.getTargetId(), output);
            }

            ExtraCounts extraCounts = transferExtras(connection, sourceExtras, targetExtras, request);
            connection.commit();
            committed = true;
            try {
                cacheInvalidator.run();
            } catch(RuntimeException cacheFailure) {
                // The data is already committed. Never report this as a transfer failure,
                // because a caller retry could apply a merge policy twice.
                if(plugin != null) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "Leaderboard data transfer committed, but cache invalidation failed", cacheFailure);
                }
            }
            return new TransferResult(TransferResult.Status.TRANSFERRED,
                    boardsTransferred, boardsMerged,
                    extraCounts.transferred, extraCounts.merged,
                    Collections.emptyList(), false);
        } catch(Exception exception) {
            if(connection != null && !committed) {
                try {
                    connection.rollback();
                } catch(SQLException rollbackFailure) {
                    exception.addSuppressed(rollbackFailure);
                }
            }
            if(exception instanceof TransferDataException) {
                throw (TransferDataException) exception;
            }
            throw new TransferDataException("Unable to transfer leaderboard data", exception);
        } finally {
            if(connection != null) {
                try {
                    connection.setAutoCommit(originalAutoCommit);
                } catch(SQLException ignored) {
                    // A committed transfer must not be reported as failed solely because cleanup failed.
                }
                try {
                    method.closeTransactionalConnection(connection);
                } catch(SQLException ignored) {
                    // See above; pooled connections are normally closed here.
                }
            }
        }
    }

    private BoardRows readBoardRows(Connection connection, String board, UUID sourceId, UUID targetId)
            throws SQLException {
        String sql = "select * from " + table(tablePrefix + board)
                + " where " + column("id") + " in (?, ?) order by " + column("id") + lockClause();
        DbRow source = null;
        DbRow target = null;
        try(PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sourceId.toString());
            statement.setString(2, targetId.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                while(resultSet.next()) {
                    DbRow row = new DbRow(resultSet);
                    if(sourceId.equals(row.getId())) {
                        source = row;
                    } else if(targetId.equals(row.getId())) {
                        target = row;
                    }
                }
            }
        }
        return new BoardRows(board, source, target);
    }

    private DbRow readPlayerRow(Connection connection, String board, UUID playerId) throws SQLException {
        String sql = "select * from " + table(tablePrefix + board)
                + " where " + column("id") + "=?" + lockClause();
        try(PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? new DbRow(resultSet) : null;
            }
        }
    }

    private Map<String, String> readExtras(Connection connection, UUID id) throws SQLException {
        Map<String, String> extras = new LinkedHashMap<>();
        String sql = "select " + column("placeholder") + ", " + column("value")
                + " from " + table(tablePrefix + "extras")
                + " where " + column("id") + "=? order by " + column("placeholder") + lockClause();
        try(PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                while(resultSet.next()) {
                    extras.put(resultSet.getString(1), resultSet.getString(2));
                }
            }
        }
        return extras;
    }

    private void replaceBoardRows(Connection connection, String board, UUID sourceId, UUID targetId, DbRow row)
            throws SQLException {
        String table = table(tablePrefix + board);
        try(PreparedStatement statement = connection.prepareStatement(
                "delete from " + table + " where " + column("id") + " in (?, ?)")) {
            statement.setString(1, sourceId.toString());
            statement.setString(2, targetId.toString());
            statement.executeUpdate();
        }

        StringBuilder columns = new StringBuilder("id, value, namecache, prefixcache, suffixcache, displaynamecache");
        StringBuilder parameters = new StringBuilder("?, ?, ?, ?, ?, ?");
        for(TimedType type : TimedType.values()) {
            if(type == TimedType.ALLTIME) continue;
            columns.append(", ").append(type.lowerName()).append("_delta")
                    .append(", ").append(type.lowerName()).append("_lasttotal")
                    .append(", ").append(type.lowerName()).append("_timestamp");
            parameters.append(", ?, ?, ?");
        }

        String sql = method.formatStatement("insert into " + table + " ('"
                + columns.toString().replace(", ", "', '") + "') values (" + parameters + ")");
        try(PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, row.getId().toString());
            statement.setDouble(2, row.getValue());
            statement.setString(3, row.getNamecache());
            statement.setString(4, row.getPrefixcache());
            statement.setString(5, row.getSuffixcache());
            statement.setString(6, row.getDisplaynamecache());
            int index = 6;
            for(TimedType type : TimedType.values()) {
                if(type == TimedType.ALLTIME) continue;
                statement.setDouble(++index, row.getDeltas().get(type));
                statement.setDouble(++index, row.getLastTotals().get(type));
                statement.setLong(++index, row.getTimestamps().get(type));
            }
            statement.executeUpdate();
        }
    }

    private ExtraCounts transferExtras(Connection connection, Map<String, String> sourceExtras,
                                       Map<String, String> targetExtras, TransferRequest request)
            throws SQLException {
        int transferred = 0;
        int merged = 0;
        String extrasTable = table(tablePrefix + "extras");

        for(Map.Entry<String, String> source : sourceExtras.entrySet()) {
            boolean collision = targetExtras.containsKey(source.getKey());
            if(collision) {
                merged++;
            } else {
                transferred++;
            }

            boolean sourceWins = !collision || request.getMergePolicy() == MergePolicy.SOURCE_WINS;
            if(sourceWins) {
                try(PreparedStatement delete = connection.prepareStatement(
                        "delete from " + extrasTable + " where " + column("id")
                                + "=? and " + column("placeholder") + "=?")) {
                    delete.setString(1, request.getTargetId().toString());
                    delete.setString(2, source.getKey());
                    delete.executeUpdate();
                }
                try(PreparedStatement insert = connection.prepareStatement(method.formatStatement(
                        "insert into " + extrasTable + " ('id', 'placeholder', 'value') values (?, ?, ?)"))) {
                    insert.setString(1, request.getTargetId().toString());
                    insert.setString(2, source.getKey());
                    insert.setString(3, source.getValue());
                    insert.executeUpdate();
                }
            }
        }

        try(PreparedStatement deleteSource = connection.prepareStatement(
                "delete from " + extrasTable + " where " + column("id") + "=?")) {
            deleteSource.setString(1, request.getSourceId().toString());
            deleteSource.executeUpdate();
        }
        return new ExtraCounts(transferred, merged);
    }

    private DbRow mergeRows(DbRow source, DbRow target, TransferRequest request) {
        DbRow selected;
        if(target == null || request.getMergePolicy() == MergePolicy.SOURCE_WINS) {
            selected = source;
        } else if(request.getMergePolicy() == MergePolicy.TARGET_WINS) {
            selected = target;
        } else if(request.getMergePolicy() == MergePolicy.SUM_SCORES) {
            selected = sumRows(source, target, request.getTargetId());
        } else {
            // REJECT_IF_TARGET_EXISTS reaches this point only when there is no target row.
            selected = source;
        }
        return withTargetIdentity(selected, request);
    }

    private DbRow sumRows(DbRow source, DbRow target, UUID targetId) {
        double combinedValue = source.getValue() + target.getValue();
        Map<TimedType, Double> deltas = new HashMap<>();
        Map<TimedType, Double> lastTotals = new HashMap<>();
        Map<TimedType, Long> timestamps = new HashMap<>();

        for(TimedType type : TimedType.values()) {
            if(type == TimedType.ALLTIME) continue;
            long sourceTimestamp = source.getTimestamps().get(type);
            long targetTimestamp = target.getTimestamps().get(type);
            if(sourceTimestamp == targetTimestamp) {
                deltas.put(type, source.getDeltas().get(type) + target.getDeltas().get(type));
                lastTotals.put(type, source.getLastTotals().get(type) + target.getLastTotals().get(type));
                timestamps.put(type, sourceTimestamp);
            } else {
                DbRow newer = sourceTimestamp > targetTimestamp ? source : target;
                double currentPeriodScore = newer.getDeltas().get(type);
                deltas.put(type, currentPeriodScore);
                lastTotals.put(type, combinedValue - currentPeriodScore);
                timestamps.put(type, Math.max(sourceTimestamp, targetTimestamp));
            }
        }

        return new DbRow(targetId, combinedValue, deltas, lastTotals, timestamps,
                target.getNamecache(), target.getPrefixcache(), target.getSuffixcache(), target.getDisplaynamecache());
    }

    private DbRow withTargetIdentity(DbRow row, TransferRequest request) {
        String name = request.getTargetName() == null ? row.getNamecache() : request.getTargetName();
        String displayName = request.getTargetDisplayName() == null
                ? row.getDisplaynamecache() : request.getTargetDisplayName();
        return new DbRow(request.getTargetId(), row.getValue(),
                new HashMap<>(row.getDeltas()), new HashMap<>(row.getLastTotals()),
                new HashMap<>(row.getTimestamps()), name, row.getPrefixcache(),
                row.getSuffixcache(), displayName);
    }

    private String table(String name) {
        return method.formatStatement("'" + name + "'");
    }

    private String column(String name) {
        return method.formatStatement("'" + name + "'");
    }

    private String lockClause() {
        return "sqlite".equals(method.getName()) ? "" : " for update";
    }

    private static final class BoardRows {
        private final String board;
        private final DbRow source;
        private final DbRow target;

        private BoardRows(String board, DbRow source, DbRow target) {
            this.board = board;
            this.source = source;
            this.target = target;
        }
    }

    private static final class ExtraCounts {
        private final int transferred;
        private final int merged;

        private ExtraCounts(int transferred, int merged) {
            this.transferred = transferred;
            this.merged = merged;
        }
    }
}
