package us.ajg0702.leaderboards.cache;

import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.utils.common.ConfigFile;

import java.sql.Connection;
import java.sql.SQLException;

public interface CacheMethod {
    Connection getConnection() throws SQLException;
    /** Returns an independently owned connection suitable for a multi-statement transaction. */
    default Connection getTransactionalConnection() throws SQLException {
        return getConnection();
    }
    void init(LeaderboardPlugin plugin, ConfigFile config, Cache cacheInstance);
    void close(Connection connection) throws SQLException;
    /** Closes a connection obtained from {@link #getTransactionalConnection()}. */
    default void closeTransactionalConnection(Connection connection) throws SQLException {
        close(connection);
    }
    int getMaxConnections();
    void shutdown();
    String formatStatement(String s);
    String getName();
    boolean requiresClose();
}
