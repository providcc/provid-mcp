package cc.provid.mcp;

import static cc.provid.mcp.data.core.StateStore.*;

import static org.junit.jupiter.api.Assertions.*;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.spi.DialectRegistry;
import cc.provid.mcp.data.infra.warehouse.doris.DorisDialect;
import cc.provid.mcp.data.infra.warehouse.mysql.MysqlUrl;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;

class DorisDialectTest {
    private static final Release CUSTOMS =
            new Release(
                    "doris",
                    "logistics.customs_declaration",
                    "logistics",
                    "customs_declaration",
                    List.of("id", "region", "freight"),
                    "total_freight",
                    "freight",
                    1,
                    true,
                    null,
                    null,
                    null,
                    null,
                    null);

    @Test
    void mysqlUrlDistinguishesInternalAndPublicHosts() {
        for (String host : List.of("127.0.0.1", "localhost", "mysql", "172.16.10.30", "10.1.2.3", "192.168.1.9")) {
            String url = MysqlUrl.build(new Source("doris", host, 9030, "demo", 1));
            assertTrue(url.contains("allowPublicKeyRetrieval=true"), url);
            assertFalse(url.contains("sslMode=verify-full"), url);
        }
        String publicUrl = MysqlUrl.build(new Source("mysql", "db.example.com", 3306, "demo", 1));
        assertTrue(publicUrl.contains("sslMode=verify-full"), publicUrl);
    }

    @Test
    void capabilityMatrixSupportsDorisNativeRlsOnly() {
        var doris = DialectRegistry.defaults().require("doris");
        assertTrue(doris.supportsNativeRls());
        assertFalse(doris.supportsCompatMode());
    }

    private record FakeResult(List<String> columns, List<List<Object>> rows) {}

    private static Connection mockDorisConnection(
            String currentUser,
            Map<String, String> grantsRow,
            SQLException rowPolicyException,
            List<List<Object>> rowPolicyRows,
            boolean outOfRegionExists) {
        return (Connection)
                Proxy.newProxyInstance(
                        DorisDialectTest.class.getClassLoader(),
                        new Class<?>[] {Connection.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "createStatement" ->
                                            mockStatement(
                                                    currentUser,
                                                    grantsRow,
                                                    rowPolicyException,
                                                    rowPolicyRows);
                                    case "prepareStatement" ->
                                            mockPrepared((String) args[0], outOfRegionExists);
                                    case "close", "setReadOnly", "setAutoCommit",
                                            "setTransactionIsolation" ->
                                            null;
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }

    private static Statement mockStatement(
            String currentUser,
            Map<String, String> grantsRow,
            SQLException rowPolicyException,
            List<List<Object>> rowPolicyRows) {
        return (Statement)
                Proxy.newProxyInstance(
                        DorisDialectTest.class.getClassLoader(),
                        new Class<?>[] {Statement.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "setQueryTimeout", "close" -> null;
                                    case "executeQuery" -> {
                                        String sql = ((String) args[0]).toUpperCase(Locale.ROOT);
                                        if (sql.contains("CURRENT_USER"))
                                            yield resultSet(
                                                    new FakeResult(
                                                            List.of("u"),
                                                            List.of(List.of(currentUser))));
                                        if (sql.contains("SHOW GRANTS"))
                                            yield resultSet(
                                                    new FakeResult(
                                                            List.of(
                                                                    "Roles",
                                                                    "GlobalPrivs",
                                                                    "CatalogPrivs",
                                                                    "DatabasePrivs",
                                                                    "TablePrivs",
                                                                    "ColPrivs"),
                                                            List.of(
                                                                    List.of(
                                                                            grantsRow.getOrDefault(
                                                                                    "Roles", ""),
                                                                            grantsRow.getOrDefault(
                                                                                    "GlobalPrivs",
                                                                                    ""),
                                                                            grantsRow.getOrDefault(
                                                                                    "CatalogPrivs",
                                                                                    ""),
                                                                            grantsRow.getOrDefault(
                                                                                    "DatabasePrivs",
                                                                                    ""),
                                                                            grantsRow.getOrDefault(
                                                                                    "TablePrivs",
                                                                                    ""),
                                                                            grantsRow.getOrDefault(
                                                                                    "ColPrivs",
                                                                                    "")))));
                                        if (sql.contains("SHOW ROW POLICY")) {
                                            if (rowPolicyException != null) throw rowPolicyException;
                                            yield resultSet(
                                                    new FakeResult(
                                                            List.of(
                                                                    "Database",
                                                                    "Table",
                                                                    "User",
                                                                    "WherePredicate",
                                                                    "FilterType"),
                                                            rowPolicyRows));
                                        }
                                        if (sql.contains("WHERE 1=0"))
                                            yield resultSet(
                                                    new FakeResult(
                                                            List.of("id", "region", "freight"),
                                                            List.of()));
                                        throw new SQLException("Unexpected SQL: " + sql);
                                    }
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }

    private static PreparedStatement mockPrepared(String sql, boolean outOfRegionExists) {
        return (PreparedStatement)
                Proxy.newProxyInstance(
                        DorisDialectTest.class.getClassLoader(),
                        new Class<?>[] {PreparedStatement.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "setQueryTimeout", "setString", "close" -> null;
                                    case "executeQuery" -> {
                                        if (sql.contains("IS NULL OR"))
                                            yield resultSet(
                                                    new FakeResult(
                                                            List.of("scope"),
                                                            outOfRegionExists
                                                                    ? List.of(List.of("SZ"))
                                                                    : List.of()));
                                        throw new SQLException("Unexpected prepared: " + sql);
                                    }
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }

    private static ResultSet resultSet(FakeResult data) {
        final int[] index = {-1};
        return (ResultSet)
                Proxy.newProxyInstance(
                        DorisDialectTest.class.getClassLoader(),
                        new Class<?>[] {ResultSet.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "next" -> ++index[0] < data.rows().size();
                                    case "getString" -> {
                                        int col =
                                                args[0] instanceof Integer i
                                                        ? i - 1
                                                        : data.columns().indexOf((String) args[0]);
                                        yield Objects.toString(
                                                data.rows().get(index[0]).get(col), null);
                                    }
                                    case "close" -> null;
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }

    private static Access access(String login, String region, boolean compat, Release release) {
        var actor = new Auth.Identity("d", "reader", false, true, 1, null, Auth.now() + 60);
        var src = new Source("doris", "172.16.10.30", 9030, release.namespace(), 1);
        var principal = new Principal("doris", login, "pw", region, true, 1, Map.of(), compat);
        return new Access(actor, src, "p1", principal, release);
    }

    @Test
    void nativeRlsVerificationWithCustomScopeAndStrictIsolation() throws Exception {
        var dialect = new DorisDialect();

        // Quoted CURRENT_USER() and non-admin SHOW ROW POLICY 1227 fall back to negative probe.
        var strictAccess = access("dm_sh", "SH", false, CUSTOMS);
        assertEquals("native_rls", dialect.isolationMode(strictAccess));
        var strictGrants =
                Map.of(
                        "ColPrivs",
                        "internal.logistics.customs_declaration: Select_priv[id, region, freight]");
        var okNoAdminPolicy =
                mockDorisConnection(
                        "'dm_sh'@'%'",
                        strictGrants,
                        new SQLException("Access denied; you need ADMIN privilege", "42000", 1227),
                        List.of(),
                        false);
        dialect.verify(okNoAdminPolicy, strictAccess);

        // If negative probe detects out-of-region row when SHOW ROW POLICY is unavailable, reject.
        var leakyStrict =
                mockDorisConnection(
                        "'dm_sh'@'%'",
                        strictGrants,
                        new SQLException("Access denied; you need ADMIN privilege", "42000", 1227),
                        List.of(),
                        true);
        assertThrows(Problem.class, () -> dialect.verify(leakyStrict, strictAccess));

        // Custom scopeColumn ("sales_zone") verified via SHOW ROW POLICY + negative probe.
        var zoneRelease =
                new Release(
                        "doris",
                        "data_warehouse.ads_sales",
                        "data_warehouse",
                        "ads_sales",
                        List.of("id", "sales_zone", "amount"),
                        null,
                        null,
                        1,
                        true,
                        List.of(),
                        null,
                        null,
                        List.of(),
                        Map.of(),
                        "sales_zone");
        var zoneAccess = access("dm_eu", "EU", false, zoneRelease);
        var zoneConn =
                mockDorisConnection(
                        "'dm_eu'@'%'",
                        Map.of(
                                "ColPrivs",
                                "internal.data_warehouse.ads_sales: Select_priv[id, sales_zone, amount]"),
                        null,
                        List.of(
                                List.of(
                                        "data_warehouse",
                                        "ads_sales",
                                        "'dm_eu'@'%'",
                                        "(`sales_zone` = 'EU')",
                                        "RESTRICTIVE")),
                        false);
        dialect.verify(zoneConn, zoneAccess);

        // Compat mode and broad GlobalPrivs are both rejected on Doris.
        var compatAccess = access("readonly_dw", "SH", true, CUSTOMS);
        var broadConn =
                mockDorisConnection(
                        "'readonly_dw'@'%'",
                        Map.of("GlobalPrivs", "Select_priv"),
                        null,
                        List.of(),
                        false);
        assertThrows(Problem.class, () -> dialect.verify(broadConn, compatAccess));
        assertThrows(
                Problem.class,
                () -> dialect.verify(broadConn, access("readonly_dw", "SH", false, CUSTOMS)));
    }
}
