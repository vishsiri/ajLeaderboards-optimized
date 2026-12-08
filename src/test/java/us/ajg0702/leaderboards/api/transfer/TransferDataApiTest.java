package us.ajg0702.leaderboards.api.transfer;

import com.google.gson.Gson;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.boards.TimedType;
import us.ajg0702.leaderboards.cache.Cache;
import us.ajg0702.leaderboards.cache.CacheMethod;
import us.ajg0702.utils.common.ConfigFile;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(Parameterized.class)
public class TransferDataApiTest {
    @Parameterized.Parameters(name = "{0}")
    public static Collection<Object[]> storageMethods() {
        return Arrays.asList(new Object[][]{
                {"h2", "jdbc:h2:mem:transfer_h2"},
                {"sqlite", "jdbc:sqlite::memory:"},
                {"mysql", "jdbc:h2:mem:transfer_mysql;MODE=MySQL"}
        });
    }

    private final String methodName;
    private final String jdbcUrl;
    private Connection connection;
    private TransferDataApi api;
    private AtomicInteger invalidations;
    private UUID source;
    private UUID target;

    public TransferDataApiTest(String methodName, String jdbcUrl) {
        this.methodName = methodName;
        this.jdbcUrl = jdbcUrl;
    }

    @Before
    public void setUp() throws Exception {
        connection = DriverManager.getConnection(jdbcUrl);
        TestCacheMethod method = new TestCacheMethod(methodName, connection);
        createBoard(method, "lb_coins", false);
        createBoard(method, "lb_blocks", false);
        createExtras(method);
        invalidations = new AtomicInteger();
        api = new TransferDataApi(method, "lb_",
                () -> Arrays.asList("coins", "blocks"), invalidations::incrementAndGet);
        source = UUID.randomUUID();
        target = UUID.randomUUID();
    }

    @After
    public void tearDown() throws Exception {
        connection.close();
    }

    @Test
    public void movesEveryBoardAndExtraAndUpdatesIdentity() throws Exception {
        insertRow("lb_coins", source, 125, 1000, 25, 100, "old-name");
        insertRow("lb_blocks", source, 40, 1000, 10, 30, "old-name");
        insertExtra(source, "vault_prefix", "old-extra");

        TransferResult result = api.transferData(TransferRequest.builder(source, target)
                .mergePolicy(MergePolicy.REJECT_IF_TARGET_EXISTS)
                .targetName("new-name")
                .targetDisplayName("New Name")
                .build());

        assertEquals(TransferResult.Status.TRANSFERRED, result.getStatus());
        assertEquals(2, result.getBoardsTransferred());
        assertEquals(0, result.getBoardsMerged());
        assertEquals(1, result.getExtrasTransferred());
        assertEquals(0, countRows("lb_coins", source));
        assertEquals(125D, readDouble("lb_coins", target, "value"), 0D);
        assertEquals("new-name", readString("lb_coins", target, "namecache"));
        assertEquals("New Name", readString("lb_coins", target, "displaynamecache"));
        assertEquals("old-extra", readExtra(target, "vault_prefix"));
        assertNull(readExtra(source, "vault_prefix"));
        assertEquals(1, invalidations.get());
    }

    @Test
    public void exportsPortableSnapshotWithoutChangingData() throws Exception {
        insertRow("lb_coins", source, 125, 1000, 25, 100, "snapshot-name");
        insertExtra(source, "vault_prefix", "snapshot-extra");

        TransferSnapshot snapshot = api.exportData(source);

        assertEquals(source, snapshot.getPlayerId());
        assertEquals(1, snapshot.getBoards().size());
        assertEquals(125D, snapshot.getBoards().get("coins").getValue(), 0D);
        assertEquals("snapshot-name", snapshot.getBoards().get("coins").getName());
        assertEquals("snapshot-extra", snapshot.getExtras().get("vault_prefix"));
        String json = new Gson().toJson(snapshot);
        assertTrue(json.contains("\"playerId\":\"" + source + "\""));
        assertTrue(json.contains("\"coins\""));
        assertEquals(1, countRows("lb_coins", source));
        assertEquals("snapshot-extra", readExtra(source, "vault_prefix"));
        assertEquals(0, invalidations.get());
    }

    @Test
    public void rejectPolicyReturnsConflictsWithoutChangingAnything() throws Exception {
        insertRow("lb_coins", source, 10, 1000, 4, 6, "source");
        insertRow("lb_blocks", target, 99, 1000, 9, 90, "target");

        TransferResult result = api.transferData(source, target, MergePolicy.REJECT_IF_TARGET_EXISTS);

        assertEquals(TransferResult.Status.TARGET_CONFLICT, result.getStatus());
        assertEquals(Collections.singletonList("blocks"), result.getConflictingBoards());
        assertEquals(10D, readDouble("lb_coins", source, "value"), 0D);
        assertEquals(99D, readDouble("lb_blocks", target, "value"), 0D);
        assertEquals(0, invalidations.get());
    }

    @Test
    public void sourceAndTargetWinPoliciesAreDeterministic() throws Exception {
        insertRow("lb_coins", source, 10, 1000, 4, 6, "source");
        insertRow("lb_coins", target, 90, 1000, 9, 81, "target");
        insertExtra(source, "rank", "source-rank");
        insertExtra(target, "rank", "target-rank");

        TransferResult sourceWins = api.transferData(source, target, MergePolicy.SOURCE_WINS);
        assertEquals(1, sourceWins.getBoardsMerged());
        assertEquals(10D, readDouble("lb_coins", target, "value"), 0D);
        assertEquals("source-rank", readExtra(target, "rank"));

        UUID secondSource = UUID.randomUUID();
        insertRow("lb_coins", secondSource, 25, 1000, 5, 20, "second-source");
        insertExtra(secondSource, "rank", "second-rank");
        TransferResult targetWins = api.transferData(secondSource, target, MergePolicy.TARGET_WINS);
        assertEquals(1, targetWins.getBoardsMerged());
        assertEquals(10D, readDouble("lb_coins", target, "value"), 0D);
        assertEquals("source-rank", readExtra(target, "rank"));
        assertEquals(0, countRows("lb_coins", secondSource));
    }

    @Test
    public void sumPolicyPreservesTimedMathAcrossEqualAndDifferentResetWindows() throws Exception {
        insertRow("lb_coins", source, 100, 1000, 20, 80, "source");
        insertRow("lb_coins", target, 50, 1000, 5, 45, "target");
        insertRow("lb_blocks", source, 60, 2000, 7, 53, "source");
        insertRow("lb_blocks", target, 40, 1000, 9, 31, "target");
        insertExtra(source, "rank", "source-rank");
        insertExtra(target, "rank", "target-rank");

        TransferResult result = api.transferData(source, target, MergePolicy.SUM_SCORES);

        assertEquals(2, result.getBoardsMerged());
        assertEquals(150D, readDouble("lb_coins", target, "value"), 0D);
        assertEquals(25D, readDouble("lb_coins", target, "daily_delta"), 0D);
        assertEquals(125D, readDouble("lb_coins", target, "daily_lasttotal"), 0D);
        assertEquals(100D, readDouble("lb_blocks", target, "value"), 0D);
        assertEquals(7D, readDouble("lb_blocks", target, "daily_delta"), 0D);
        assertEquals(93D, readDouble("lb_blocks", target, "daily_lasttotal"), 0D);
        assertEquals(2000L, (long) readDouble("lb_blocks", target, "daily_timestamp"));
        assertEquals("target-rank", readExtra(target, "rank"));
    }

    @Test
    public void rollsBackEarlierBoardsWhenALaterInsertFails() throws Exception {
        TestCacheMethod method = new TestCacheMethod(methodName, connection);
        // Boards are processed alphabetically: blocks commits its statements first,
        // then the constrained coins insert fails and must roll blocks back too.
        dropTable(method, "lb_coins");
        createBoard(method, "lb_coins", true);
        insertRow("lb_coins", source, 10, 1000, 4, 6, "source");
        insertRow("lb_blocks", source, 20, 1000, 5, 15, "source");

        try {
            api.transferData(source, target, MergePolicy.SOURCE_WINS);
            fail("Expected transfer failure");
        } catch(TransferDataException expected) {
            assertNotNull(expected.getCause());
        }

        assertEquals(10D, readDouble("lb_coins", source, "value"), 0D);
        assertEquals(20D, readDouble("lb_blocks", source, "value"), 0D);
        assertEquals(0, countRows("lb_coins", target));
        assertEquals(0, invalidations.get());
    }

    @Test
    public void reportsNoSourceDataWithoutInvalidatingCaches() throws Exception {
        TransferResult result = api.transferData(source, target, MergePolicy.SOURCE_WINS);
        assertEquals(TransferResult.Status.NO_SOURCE_DATA, result.getStatus());
        assertEquals(0, invalidations.get());
    }

    private void createBoard(TestCacheMethod method, String name, boolean rejectTarget) throws SQLException {
        StringBuilder sql = new StringBuilder("create table ").append(method.table(name))
                .append(" (").append(method.column("id")).append(" varchar(36) primary key")
                .append(rejectTarget ? " check (" + method.column("id") + " <> '" + target + "')" : "")
                .append(", ").append(method.column("value")).append(" decimal(65,2), ")
                .append(method.column("namecache")).append(" varchar(64), ")
                .append(method.column("prefixcache")).append(" varchar(255), ")
                .append(method.column("suffixcache")).append(" varchar(255), ")
                .append(method.column("displaynamecache")).append(" varchar(255)");
        for(TimedType type : TimedType.values()) {
            if(type == TimedType.ALLTIME) continue;
            sql.append(", ").append(method.column(type.lowerName() + "_delta")).append(" decimal(65,2)")
                    .append(", ").append(method.column(type.lowerName() + "_lasttotal")).append(" decimal(65,2)")
                    .append(", ").append(method.column(type.lowerName() + "_timestamp")).append(" bigint");
        }
        sql.append(")");
        try(Statement statement = connection.createStatement()) {
            statement.executeUpdate(sql.toString());
        }
    }

    private void createExtras(TestCacheMethod method) throws SQLException {
        try(Statement statement = connection.createStatement()) {
            statement.executeUpdate("create table " + method.table("lb_extras")
                    + " (" + method.column("id") + " varchar(36), "
                    + method.column("placeholder") + " varchar(255), "
                    + method.column("value") + " varchar(2048))");
        }
    }

    private void dropTable(TestCacheMethod method, String name) throws SQLException {
        try(Statement statement = connection.createStatement()) {
            statement.executeUpdate("drop table " + method.table(name));
        }
    }

    private void insertRow(String table, UUID id, double value, long timestamp,
                           double delta, double lastTotal, String name) throws SQLException {
        StringBuilder columns = new StringBuilder(quote("id") + "," + quote("value") + ","
                + quote("namecache") + "," + quote("prefixcache") + ","
                + quote("suffixcache") + "," + quote("displaynamecache"));
        StringBuilder values = new StringBuilder("?,?,?,?,?,?");
        for(TimedType type : TimedType.values()) {
            if(type == TimedType.ALLTIME) continue;
            columns.append(",").append(quote(type.lowerName() + "_delta")).append(",")
                    .append(quote(type.lowerName() + "_lasttotal")).append(",")
                    .append(quote(type.lowerName() + "_timestamp"));
            values.append(",?,?,?");
        }
        try(PreparedStatement statement = connection.prepareStatement(
                "insert into " + quote(table) + " (" + columns + ") values (" + values + ")")) {
            statement.setString(1, id.toString());
            statement.setDouble(2, value);
            statement.setString(3, name);
            statement.setString(4, "prefix");
            statement.setString(5, "suffix");
            statement.setString(6, name);
            int index = 6;
            for(TimedType type : TimedType.values()) {
                if(type == TimedType.ALLTIME) continue;
                statement.setDouble(++index, delta);
                statement.setDouble(++index, lastTotal);
                statement.setLong(++index, timestamp);
            }
            statement.executeUpdate();
        }
    }

    private void insertExtra(UUID id, String placeholder, String value) throws SQLException {
        try(PreparedStatement statement = connection.prepareStatement(
                "insert into " + quote("lb_extras") + " (" + quote("id") + ","
                        + quote("placeholder") + "," + quote("value") + ") values (?,?,?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, placeholder);
            statement.setString(3, value);
            statement.executeUpdate();
        }
    }

    private int countRows(String table, UUID id) throws SQLException {
        try(PreparedStatement statement = connection.prepareStatement(
                "select count(*) from " + quote(table) + " where " + quote("id") + "=?")) {
            statement.setString(1, id.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }

    private double readDouble(String table, UUID id, String column) throws SQLException {
        try(PreparedStatement statement = connection.prepareStatement(
                "select " + quote(column) + " from " + quote(table) + " where " + quote("id") + "=?")) {
            statement.setString(1, id.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getDouble(1);
            }
        }
    }

    private String readString(String table, UUID id, String column) throws SQLException {
        try(PreparedStatement statement = connection.prepareStatement(
                "select " + quote(column) + " from " + quote(table) + " where " + quote("id") + "=?")) {
            statement.setString(1, id.toString());
            try(ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next());
                return resultSet.getString(1);
            }
        }
    }

    private String readExtra(UUID id, String placeholder) throws SQLException {
        try(PreparedStatement statement = connection.prepareStatement(
                "select " + quote("value") + " from " + quote("lb_extras")
                        + " where " + quote("id") + "=? and " + quote("placeholder") + "=?")) {
            statement.setString(1, id.toString());
            statement.setString(2, placeholder);
            try(ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }

    private String quote(String table) {
        return "mysql".equals(methodName) ? "`" + table + "`" : "\"" + table + "\"";
    }

    private static final class TestCacheMethod implements CacheMethod {
        private final String name;
        private final Connection connection;

        private TestCacheMethod(String name, Connection connection) {
            this.name = name;
            this.connection = connection;
        }

        private String table(String table) {
            return formatStatement("'" + table + "'");
        }

        private String column(String column) {
            return formatStatement("'" + column + "'");
        }

        @Override public Connection getConnection() { return connection; }
        @Override public void init(LeaderboardPlugin plugin, ConfigFile config, Cache cacheInstance) {}
        @Override public void close(Connection connection) {}
        @Override public int getMaxConnections() { return 1; }
        @Override public void shutdown() {}
        @Override public String formatStatement(String sql) {
            return sql.replace("'", "mysql".equals(name) ? "`" : "\"");
        }
        @Override public String getName() { return name; }
        @Override public boolean requiresClose() { return false; }
    }
}
