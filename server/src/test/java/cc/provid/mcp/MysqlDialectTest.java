package cc.provid.mcp;

import static cc.provid.mcp.data.core.StateStore.*;

import static org.junit.jupiter.api.Assertions.*;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.data.core.Metric;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.spi.DialectRegistry;
import cc.provid.mcp.data.core.spi.JdbcDialect;
import cc.provid.mcp.data.infra.warehouse.mysql.MysqlDialect;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;

class MysqlDialectTest {
    private static final Release ORDERS =
            new Release(
                    "my",
                    "demo.orders",
                    "demo",
                    "orders",
                    List.of("order_id", "region", "amount"),
                    "total_amount",
                    "amount",
                    1,
                    true,
                    null,
                    null,
                    null,
                    null,
                    null);

    @Test
    void registryLoadsBuiltinsAndSupportsCustomJdbcDialects() {
        var registry = DialectRegistry.defaults();
        assertTrue(registry.kinds().containsAll(List.of("postgres", "doris", "mysql")));
        assertTrue(registry.require("postgres").supportsNativeRls());
        assertFalse(registry.require("mysql").supportsNativeRls());

        JdbcDialect custom =
                new JdbcDialect() {
                    @Override
                    public String kind() {
                        return "clickhouse";
                    }

                    @Override
                    public String jdbcUrl(Source source) {
                        return "jdbc:clickhouse://" + source.host() + ":" + source.port();
                    }

                    @Override
                    public Map<String, Object> inspect(Connection c, Source source) {
                        return Map.of();
                    }

                    @Override
                    public void verify(Connection c, Access access) {}
                };
        var extended = new DialectRegistry(List.of(custom));
        assertTrue(extended.kinds().containsAll(List.of("clickhouse", "postgres", "doris", "mysql")));
        assertEquals("clickhouse", extended.require("clickhouse").kind());
    }

    @Test
    void queryPlanUsesMysqlNullOrderingWithoutNullsClause() {
        var principal = new Principal("my", "dm_east", "", "east", true, 1, Map.of(), true);
        var plan =
                QueryPlan.detail(
                        ORDERS,
                        Map.of(
                                "sql",
                                "SELECT order_id, amount FROM demo.orders ORDER BY amount DESC,"
                                        + " order_id ASC"));
        var bound = plan.compile(ORDERS, principal, QueryPlan.SqlSyntax.MYSQL);
        assertFalse(bound.sql().contains("NULLS LAST"));
        assertFalse(bound.sql().contains("NULLS FIRST"));
        assertTrue(bound.sql().contains("ORDER BY `amount` DESC,`order_id` ASC"));
        assertTrue(bound.sql().contains("WHERE `region` = ?"));

        var snapMetric =
                new Metric(
                        "last_amt",
                        "期末",
                        null,
                        "last",
                        "amount",
                        null,
                        "dt",
                        "day",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        var snapRelease =
                new Release(
                        "my",
                        "demo.orders",
                        "demo",
                        "orders",
                        List.of("order_id", "region", "amount", "dt"),
                        null,
                        null,
                        1,
                        true,
                        List.of(snapMetric),
                        null,
                        null,
                        null,
                        null);
        var snapPlan =
                QueryPlan.metrics(
                        snapRelease,
                        Map.of(
                                "metric_ids",
                                List.of("last_amt"),
                                "period",
                                Map.of("from", "2026-01-01", "to_exclusive", "2026-01-02")));
        var snapBound = snapPlan.compile(snapRelease, principal, QueryPlan.SqlSyntax.MYSQL);
        assertFalse(snapBound.sql().contains("NULLS LAST"));
        assertTrue(snapBound.sql().contains("ORDER BY `dt` DESC) AS __dm_rank"));
    }

    private record FakeResult(List<String> columns, List<List<Object>> rows) {}

    private static Connection mockConnection(
            String currentUser,
            List<String> grants,
            String tableType,
            List<String> allTableColumns,
            boolean outOfRegionRowExists) {
        return (Connection)
                Proxy.newProxyInstance(
                        MysqlDialectTest.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "createStatement" -> mockStatement(currentUser, grants);
                                case "prepareStatement" ->
                                        mockPrepared(
                                                (String) args[0],
                                                tableType,
                                                allTableColumns,
                                                outOfRegionRowExists);
                                case "close", "setReadOnly", "setAutoCommit",
                                        "setTransactionIsolation" ->
                                        null;
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    private static Statement mockStatement(String currentUser, List<String> grants) {
        return (Statement)
                Proxy.newProxyInstance(
                        MysqlDialectTest.class.getClassLoader(),
                        new Class<?>[] {Statement.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "setQueryTimeout", "close" -> null;
                                case "executeQuery" -> {
                                    String sql = ((String) args[0]).toUpperCase(Locale.ROOT);
                                    if (sql.contains("VERSION()"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("v", "u"),
                                                        List.of(List.of("8.4.3", currentUser))));
                                    if (sql.contains("CURRENT_USER"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("u"), List.of(List.of(currentUser))));
                                    if (sql.contains("SHOW GRANTS"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("g"),
                                                        grants.stream()
                                                                .<List<Object>>map(List::of)
                                                                .toList()));
                                    throw new SQLException("Unexpected query: " + sql);
                                }
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    private static PreparedStatement mockPrepared(
            String sql,
            String tableType,
            List<String> allTableColumns,
            boolean outOfRegionRowExists) {
        return (PreparedStatement)
                Proxy.newProxyInstance(
                        MysqlDialectTest.class.getClassLoader(),
                        new Class<?>[] {PreparedStatement.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "setQueryTimeout", "setString", "close" -> null;
                                case "executeQuery" -> {
                                    String upper = sql.toUpperCase(Locale.ROOT);
                                    if (upper.contains("FROM INFORMATION_SCHEMA.COLUMNS")
                                            && upper.contains("JOIN INFORMATION_SCHEMA.TABLES"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of(
                                                                "TABLE_SCHEMA",
                                                                "TABLE_NAME",
                                                                "TABLE_TYPE",
                                                                "COLUMN_NAME",
                                                                "COLUMN_TYPE",
                                                                "COLUMN_COMMENT",
                                                                "COLUMN_KEY"),
                                                        allTableColumns.stream()
                                                                .<List<Object>>map(
                                                                        col ->
                                                                                List.of(
                                                                                        "demo",
                                                                                        "orders",
                                                                                        tableType,
                                                                                        col,
                                                                                        "varchar(64)",
                                                                                        "",
                                                                                        "order_id"
                                                                                                        .equals(
                                                                                                                col)
                                                                                                ? "PRI"
                                                                                                : ""))
                                                                .toList()));
                                    if (upper.contains("FROM INFORMATION_SCHEMA.COLUMNS"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("COLUMN_NAME"),
                                                        allTableColumns.stream()
                                                                .<List<Object>>map(List::of)
                                                                .toList()));
                                    if (upper.contains("FROM INFORMATION_SCHEMA.TABLES"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("TABLE_TYPE"),
                                                        List.of(List.of(tableType))));
                                    if (upper.contains("WHERE `REGION` IS NULL OR `REGION` <> ?"))
                                        yield resultSet(
                                                new FakeResult(
                                                        List.of("region"),
                                                        outOfRegionRowExists
                                                                ? List.of(List.of("west"))
                                                                : List.of()));
                                    throw new SQLException("Unexpected prepared sql: " + sql);
                                }
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    private static ResultSet resultSet(FakeResult data) {
        final int[] index = {-1};
        return (ResultSet)
                Proxy.newProxyInstance(
                        MysqlDialectTest.class.getClassLoader(),
                        new Class<?>[] {ResultSet.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "next" -> ++index[0] < data.rows().size();
                                case "getString" -> {
                                    Object v =
                                            args[0] instanceof Integer i
                                                    ? data.rows().get(index[0]).get(i - 1)
                                                    : data.rows()
                                                            .get(index[0])
                                                            .get(
                                                                    data.columns()
                                                                            .indexOf(
                                                                                    (String)
                                                                                            args[0]));
                                    yield Objects.toString(v, null);
                                }
                                case "close" -> null;
                                default -> throw new UnsupportedOperationException(method.getName());
                            };
                        });
    }

    private static Access access(boolean compat) {
        var actor = new Auth.Identity("d", "reader", false, true, 1, null, Auth.now() + 60);
        var src = new Source("mysql", "127.0.0.1", 3306, "demo", 1);
        var principal = new Principal("my", "dm_east", "pw", "east", true, 1, Map.of(), compat);
        return new Access(actor, src, "p1", principal, ORDERS);
    }

    @Test
    void viewIsolationAndPlatformCompatVerification() throws Exception {
        var dialect = new MysqlDialect();
        var viewAccess = access(false);
        assertEquals("view_isolated", dialect.isolationMode(viewAccess));

        // Valid strict VIEW isolation passes.
        var okView =
                mockConnection(
                        "dm_east@%",
                        List.of(
                                "GRANT USAGE ON *.* TO `dm_east`@`%`",
                                "GRANT SELECT ON `demo`.`orders` TO `dm_east`@`%`"),
                        "VIEW",
                        List.of("order_id", "region", "amount"),
                        false);
        dialect.verify(okView, viewAccess);

        // VIEW returning an out-of-region row fails negative probe.
        var leakyView =
                mockConnection(
                        "dm_east@%",
                        List.of("GRANT SELECT ON `demo`.`orders` TO `dm_east`@`%`"),
                        "VIEW",
                        List.of("order_id", "region", "amount"),
                        true);
        assertThrows(Problem.class, () -> dialect.verify(leakyView, viewAccess));

        // BASE TABLE without compat=true is rejected.
        var baseStrict =
                mockConnection(
                        "dm_east@%",
                        List.of(
                                "GRANT SELECT (`order_id`, `region`, `amount`) ON `demo`.`orders` TO"
                                        + " `dm_east`@`%`"),
                        "BASE TABLE",
                        List.of("order_id", "region", "amount", "internal_note"),
                        true);
        assertThrows(Problem.class, () -> dialect.verify(baseStrict, viewAccess));

        // BASE TABLE with compat=true and exact column grants passes.
        var compatAccess = access(true);
        assertEquals("platform_compat", dialect.isolationMode(compatAccess));
        dialect.verify(baseStrict, compatAccess);

        // Table-level SELECT exposing internal_note is rejected even in compat mode.
        var wideTableGrant =
                mockConnection(
                        "dm_east@%",
                        List.of("GRANT SELECT ON `demo`.`orders` TO `dm_east`@`%`"),
                        "BASE TABLE",
                        List.of("order_id", "region", "amount", "internal_note"),
                        true);
        assertThrows(Problem.class, () -> dialect.verify(wideTableGrant, compatAccess));

        // Dangerous write / wildcard / grant option privileges are rejected.
        for (String dangerous :
                List.of(
                        "GRANT SELECT, INSERT ON `demo`.`orders` TO `dm_east`@`%`",
                        "GRANT SELECT ON `demo`.* TO `dm_east`@`%`",
                        "GRANT SELECT (`order_id`, `region`, `amount`) ON `demo`.`orders` TO"
                                + " `dm_east`@`%` WITH GRANT OPTION")) {
            var badConn =
                    mockConnection(
                            "dm_east@%",
                            List.of(dangerous),
                            "BASE TABLE",
                            List.of("order_id", "region", "amount"),
                            true);
            assertThrows(Problem.class, () -> dialect.verify(badConn, compatAccess));
        }

        // Metadata inspect reports rlsSupported=false cleanly.
        var report = dialect.inspect(okView, new Source("mysql", "127.0.0.1", 3306, "demo", 1));
        assertEquals(false, report.get("rlsSupported"));
        assertEquals("dm_east@%", report.get("identity"));
    }
}
