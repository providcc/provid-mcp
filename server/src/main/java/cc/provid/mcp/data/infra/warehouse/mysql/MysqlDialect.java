package cc.provid.mcp.data.infra.warehouse.mysql;

import static cc.provid.mcp.platform.Problem.allowed;
import static cc.provid.mcp.platform.Problem.id;
import static cc.provid.mcp.platform.Problem.require;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.JdbcDialect;
import cc.provid.mcp.data.core.spi.LineageGraph;

import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Independent MySQL compatibility adapter.
 *
 * <p>MySQL lacks PostgreSQL-style native row-level security. This adapter enforces read-only and
 * exact column-level privileges and supports two explicit isolation modes:
 * <ul>
 *   <li>{@code view_isolated} (default, {@code compat=false}): target object must be a {@code VIEW}
 *       whose negative probe proves no rows outside {@code principal.region()} are readable.
 *   <li>{@code platform_compat} ({@code compat=true}): allows a {@code BASE TABLE} with exact
 *       column-level {@code SELECT} grants while {@link QueryPlan} injects mandatory {@code WHERE
 *       region = ?}.
 * </ul>
 */
@Component
public final class MysqlDialect implements JdbcDialect {
    private static final Pattern SELECT_GRANT =
            Pattern.compile(
                    "(?i)^GRANT\\s+SELECT(?:\\s*\\(([^)]+)\\))?\\s+ON\\s+[`']?([A-Za-z_][A-Za-z_0-9]*)[`']?\\.[`']?([A-Za-z_][A-Za-z_0-9]*)[`']?\\s+TO\\s+.+$");
    private static final Pattern USAGE_GRANT =
            Pattern.compile("(?i)^GRANT\\s+USAGE\\s+ON\\s+\\*\\.\\*\\s+TO\\s+.+$");

    @Override
    public String kind() {
        return "mysql";
    }

    @Override
    public String displayName() {
        return "MySQL (兼容模式/受限视图)";
    }

    @Override
    public boolean supportsNativeRls() {
        return false;
    }

    @Override
    public boolean supportsCursorPagination() {
        return true;
    }

    @Override
    public QueryPlan.SqlSyntax sqlSyntax() {
        return QueryPlan.SqlSyntax.MYSQL;
    }

    @Override
    public String jdbcUrl(StateStore.Source src) {
        return MysqlUrl.build(src);
    }

    @Override
    public String isolationMode(Access access) {
        return access.principal().compat() ? "platform_compat" : "view_isolated";
    }

    @Override
    public void prepareSession(Connection c, Access access, QueryPlan plan) throws SQLException {
        c.setReadOnly(true);
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        c.setAutoCommit(false);
        MysqlUrl.applyTimeZone(c, plan);
        try (var st = c.createStatement()) {
            st.execute("SET SESSION MAX_EXECUTION_TIME=15000");
        } catch (SQLException ignored) {
            // Older MySQL / MariaDB variants rely on JDBC Statement.setQueryTimeout.
        }
    }

    @Override
    public boolean isTimeout(SQLException e) {
        return e.getErrorCode() == 3024 || e.getErrorCode() == 1969;
    }

    @Override
    public Map<String, Object> inspect(Connection c, StateStore.Source src) throws SQLException {
        c.setReadOnly(true);
        var items = new ArrayList<Map<String, Object>>();
        try (var st =
                c.prepareStatement(
                        """
SELECT c.TABLE_SCHEMA,c.TABLE_NAME,t.TABLE_TYPE,c.COLUMN_NAME,c.COLUMN_TYPE,c.COLUMN_COMMENT,c.COLUMN_KEY
FROM information_schema.columns c JOIN information_schema.tables t
ON t.TABLE_SCHEMA=c.TABLE_SCHEMA AND t.TABLE_NAME=c.TABLE_NAME
WHERE c.TABLE_SCHEMA=? ORDER BY c.TABLE_NAME,c.ORDINAL_POSITION LIMIT 1001
""")) {
            st.setString(1, src.database());
            st.setQueryTimeout(10);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String tableType = rs.getString(3);
                    items.add(
                            Map.of(
                                    "schema",
                                    rs.getString(1),
                                    "table",
                                    rs.getString(2),
                                    "kind",
                                    tableType,
                                    "column",
                                    rs.getString(4),
                                    "type",
                                    rs.getString(5),
                                    "comment",
                                    Objects.toString(rs.getString(6), ""),
                                    "primary",
                                    "PRI".equals(rs.getString(7)),
                                    "rls",
                                    "VIEW".equalsIgnoreCase(tableType)
                                            ? "受限视图"
                                            : "无原生RLS(兼容模式)",
                                    "refresh",
                                    "N/A"));
                }
            }
        }
        try (var st = c.createStatement();
                var rs = st.executeQuery("SELECT VERSION(), CURRENT_USER()")) {
            allowed(rs.next());
            return Map.of(
                    "version",
                    rs.getString(1),
                    "identity",
                    rs.getString(2),
                    "rlsSupported",
                    false,
                    "columns",
                    items.subList(0, Math.min(1000, items.size())),
                    "truncated",
                    items.size() > 1000);
        }
    }

    @Override
    public void verify(Connection c, Access access) throws SQLException {
        var p = access.principal();
        var r = access.release();
        allowed(
                !Set.of("root", "admin").contains(p.login().toLowerCase(Locale.ROOT))
                        && access.source().database().equals(r.namespace()));
        try (var st = c.createStatement()) {
            st.setQueryTimeout(10);
            try (var rs = st.executeQuery("SELECT CURRENT_USER()")) {
                allowed(rs.next());
                String current = rs.getString(1);
                int at = current == null ? -1 : current.indexOf('@');
                allowed(at > 0 && p.login().equals(current.substring(0, at)));
            }
            boolean tableSelect = false;
            var grantedColumns = new HashSet<String>();
            try (var rs = st.executeQuery("SHOW GRANTS")) {
                boolean any = false;
                while (rs.next()) {
                    any = true;
                    String grant = Objects.toString(rs.getString(1), "").trim();
                    allowed(!grant.toUpperCase(Locale.ROOT).contains("WITH GRANT OPTION"));
                    if (USAGE_GRANT.matcher(grant).matches()) continue;
                    Matcher m = SELECT_GRANT.matcher(grant);
                    allowed(m.matches());
                    if (r.namespace().equals(m.group(2)) && r.table().equals(m.group(3))) {
                        if (m.group(1) == null) tableSelect = true;
                        else {
                            for (String col : m.group(1).split(",")) {
                                String cleaned = col.replace("`", "").replace("'", "").trim();
                                if (!cleaned.isEmpty()) grantedColumns.add(cleaned);
                            }
                        }
                    }
                }
                allowed(any);
            }
            if (tableSelect) {
                try (var cols =
                        c.prepareStatement(
                                """
SELECT COLUMN_NAME FROM information_schema.columns
WHERE TABLE_SCHEMA=? AND TABLE_NAME=?
""")) {
                    cols.setQueryTimeout(10);
                    cols.setString(1, r.namespace());
                    cols.setString(2, r.table());
                    try (var rs = cols.executeQuery()) {
                        while (rs.next()) grantedColumns.add(rs.getString(1));
                    }
                }
            }
            allowed(grantedColumns.equals(Set.copyOf(r.columns())));
        }

        String tableType;
        try (var tbl =
                c.prepareStatement(
                        """
SELECT TABLE_TYPE FROM information_schema.tables
WHERE TABLE_SCHEMA=? AND TABLE_NAME=?
""")) {
            tbl.setQueryTimeout(10);
            tbl.setString(1, r.namespace());
            tbl.setString(2, r.table());
            try (var rs = tbl.executeQuery()) {
                allowed(rs.next());
                tableType = rs.getString(1);
            }
        }
        boolean isView = "VIEW".equalsIgnoreCase(tableType);
        allowed(isView || p.compat());
        p.checkRegion(r);
        String scopeCol = r.effectiveScopeColumn();
        if (!p.compat()) allowed(scopeCol != null && !"*".equals(p.region()));

        if (isView && !p.compat()) {
            String quotedScope = "\u0060" + id(scopeCol) + "\u0060";
            String probe =
                    "SELECT "
                            + quotedScope
                            + " FROM \u0060"
                            + id(r.namespace())
                            + "\u0060.\u0060"
                            + id(r.table())
                            + "\u0060 WHERE "
                            + quotedScope
                            + " IS NULL OR "
                            + quotedScope
                            + " <> ?"
                            + " LIMIT 1";
            try (var st = c.prepareStatement(probe)) {
                st.setQueryTimeout(10);
                st.setString(1, p.region());
                try (var rs = st.executeQuery()) {
                    allowed(!rs.next());
                }
            }
        }

        if (r.primaryKey() != null) {
            allowed(!isView);
            try (var pk =
                    c.prepareStatement(
                            """
SELECT c.COLUMN_NAME, c.DATA_TYPE
FROM information_schema.columns c
JOIN information_schema.key_column_usage k
  ON k.TABLE_SCHEMA=c.TABLE_SCHEMA AND k.TABLE_NAME=c.TABLE_NAME AND k.COLUMN_NAME=c.COLUMN_NAME
WHERE c.TABLE_SCHEMA=? AND c.TABLE_NAME=? AND k.CONSTRAINT_NAME='PRIMARY'
""")) {
                pk.setQueryTimeout(10);
                pk.setString(1, r.namespace());
                pk.setString(2, r.table());
                try (var rs = pk.executeQuery()) {
                    allowed(
                            rs.next()
                                    && r.primaryKey().equals(rs.getString(1))
                                    && Set.of("tinyint", "smallint", "mediumint", "int", "bigint")
                                            .contains(rs.getString(2).toLowerCase(Locale.ROOT))
                                    && !rs.next());
                }
            }
        }
    }

    @Override
    public String batchFingerprint(Connection c, Access a) throws SQLException {
        var r = a.release();
        if (r.primaryKey() == null) return null;
        String cols =
                String.join(
                        ",",
                        r.columns().stream()
                                .map(k -> "COALESCE(CAST(\u0060" + id(k) + "\u0060 AS CHAR),'')")
                                .toList());
        a.principal().checkRegion(r);
        String scopeCol = r.effectiveScopeColumn();
        boolean scoped = scopeCol != null && !"*".equals(a.principal().region());
        String sql =
                "SELECT COUNT(*), BIT_XOR(CRC32(CONCAT_WS('\u001f',"
                        + cols
                        + "))) FROM \u0060"
                        + id(r.namespace())
                        + "\u0060.\u0060"
                        + id(r.table())
                        + "\u0060"
                        + (scoped ? " WHERE \u0060" + id(scopeCol) + "\u0060=?" : "");
        try (var st = c.prepareStatement(sql)) {
            st.setQueryTimeout(10);
            if (scoped) st.setString(1, a.principal().region());
            try (var rs = st.executeQuery()) {
                allowed(rs.next());
                return rs.getString(1) + "/" + rs.getString(2);
            }
        }
    }

    @Override
    public Map<String, Object> lineage(Connection c, StateStore.Source src, String db)
            throws SQLException {
        c.setReadOnly(true);
        String targetDb = (db == null || db.isBlank()) ? src.database() : id(db);
        var graph = new LineageGraph(kind(), targetDb);
        MysqlUrl.loadInfoSchemaTables(c, targetDb, graph);

        var resolvedViews = new HashSet<String>();
        try (var st =
                c.prepareStatement(
                        """
SELECT VIEW_SCHEMA, VIEW_NAME, TABLE_SCHEMA, TABLE_NAME
FROM information_schema.VIEW_TABLE_USAGE
WHERE VIEW_SCHEMA = ?
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String viewId = rs.getString(1) + "." + rs.getString(2);
                    String fromId = rs.getString(3) + "." + rs.getString(4);
                    resolvedViews.add(viewId);
                    graph.addEdge(fromId, viewId, "VIEW_SOURCE");
                }
            }
        } catch (SQLException ignored) {
            // Fallback to VIEW_DEFINITION parsing below when VIEW_TABLE_USAGE is unavailable.
        }
        MysqlUrl.loadViewDefinitions(c, targetDb, graph, resolvedViews);

        try (var st =
                c.prepareStatement(
                        """
SELECT DISTINCT REFERENCED_TABLE_SCHEMA, REFERENCED_TABLE_NAME, TABLE_SCHEMA, TABLE_NAME
FROM information_schema.KEY_COLUMN_USAGE
WHERE TABLE_SCHEMA = ? AND REFERENCED_TABLE_NAME IS NOT NULL
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    graph.addEdge(
                            rs.getString(1) + "." + rs.getString(2),
                            rs.getString(3) + "." + rs.getString(4),
                            "FK_REF");
                }
            }
        } catch (SQLException ignored) {
            // Skip FK edges if metadata access is restricted.
        }
        return graph.build();
    }
}
