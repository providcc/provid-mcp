package cc.provid.mcp.data.infra.warehouse.doris;

import static cc.provid.mcp.platform.Problem.allowed;
import static cc.provid.mcp.platform.Problem.id;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.JdbcDialect;
import cc.provid.mcp.data.core.spi.LineageGraph;
import cc.provid.mcp.data.infra.warehouse.mysql.MysqlUrl;

import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.*;

// The visible policy metadata varies by server and account. Missing evidence rejects access.
@Component
public final class DorisDialect implements JdbcDialect {
    @Override
    public String kind() {
        return "doris";
    }

    @Override
    public String displayName() {
        return "Apache Doris";
    }

    @Override
    public boolean supportsNativeRls() {
        return true;
    }

    @Override
    public QueryPlan.SqlSyntax sqlSyntax() {
        return QueryPlan.SqlSyntax.DORIS;
    }

    @Override
    public String connectionInitSql() {
        return "SET query_timeout=15";
    }

    @Override
    public String jdbcUrl(StateStore.Source src) {
        return MysqlUrl.build(src);
    }

    @Override
    public void prepareSession(Connection c, Access access, QueryPlan plan) throws SQLException {
        c.setReadOnly(true);
        if (!plan.metrics().isEmpty()) MysqlUrl.applyTimeZone(c, plan);
    }

    @Override
    public boolean isTimeout(SQLException e) {
        String msg = e.getMessage();
        return e.getErrorCode() == 3024
                || e.getErrorCode() == 1969
                || (msg != null && msg.toLowerCase(Locale.ROOT).contains("query timeout"));
    }

    @Override
    public Map<String, Object> inspect(Connection c, StateStore.Source src) throws SQLException {
        var items = new ArrayList<Map<String, Object>>();
        var refresh = new HashMap<String, String>();
        try (var st = c.createStatement()) {
            st.setQueryTimeout(10);
            String db = Problem.id(src.database());
            try (var rs =
                    st.executeQuery(
                            "SELECT Name, State, RefreshState, SyncWithBaseTables FROM"
                                    + " mv_infos('database'='"
                                    + db
                                    + "') LIMIT 1000")) {
                while (rs.next())
                    refresh.put(
                            rs.getString(1),
                            rs.getString(2) + "/" + rs.getString(3) + "/sync=" + rs.getString(4));
            }
        } catch (SQLException unavailable) {
            refresh.clear();
        }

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
                    String key = Objects.toString(rs.getString(7), "");
                    items.add(
                            Map.of(
                                    "schema",
                                    rs.getString(1),
                                    "table",
                                    rs.getString(2),
                                    "kind",
                                    rs.getString(3),
                                    "column",
                                    rs.getString(4),
                                    "type",
                                    rs.getString(5),
                                    "comment",
                                    Objects.toString(rs.getString(6), ""),
                                    "primary",
                                    "PRI".equalsIgnoreCase(key) || "UNI".equalsIgnoreCase(key),
                                    "rls",
                                    "未核验",
                                    "refresh",
                                    refresh.getOrDefault(rs.getString(2), "UNKNOWN")));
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
                    true,
                    "columns",
                    items.subList(0, Math.min(1000, items.size())),
                    "truncated",
                    items.size() > 1000);
        }
    }

    private static boolean empty(String value) {
        return value == null || value.trim().matches("(?i)NULL|NONE|");
    }

    private static String normalizeUser(String raw) {
        String clean = Objects.toString(raw, "").replace("'", "").replace("`", "").trim();
        int at = clean.indexOf('@');
        return at > 0 ? clean.substring(0, at) : clean;
    }

    private static Set<String> parseTargetColPrivs(String cols, String target) {
        if (empty(cols)) return null;
        Set<String> found = null;
        for (String raw : cols.split(";")) {
            String item = raw.trim();
            if (item.isEmpty()) continue;
            allowed(
                    item.matches(
                            "internal\\.[A-Za-z0-9_]+\\.[A-Za-z0-9_]+:\\s*Select_priv\\[[\\w, ]+\\]"));
            if (item.startsWith(target + ":")) {
                found = new HashSet<>();
                for (String name : item.substring(item.indexOf('[') + 1, item.length() - 1).split(","))
                    found.add(name.trim());
            }
        }
        return found;
    }

    private static boolean isAccessDenied(SQLException e) {
        return e.getErrorCode() == 1227
                || (e.getMessage() != null
                        && e.getMessage().toLowerCase(Locale.ROOT).contains("access denied"));
    }

    private static void verifyIdentity(Statement st, StateStore.Principal p) throws SQLException {
        try (var rs = st.executeQuery("SELECT CURRENT_USER()")) {
            allowed(rs.next() && p.login().equals(normalizeUser(rs.getString(1))));
        }
    }

    private static void verifyGrants(Statement st, StateStore.Release r) throws SQLException {
        try (var rs = st.executeQuery("SHOW GRANTS")) {
            allowed(rs.next());
            allowed(
                    empty(rs.getString("Roles"))
                            && empty(rs.getString("GlobalPrivs"))
                            && empty(rs.getString("CatalogPrivs"))
                            && empty(rs.getString("TablePrivs")));
            String dbPrivs = rs.getString("DatabasePrivs");
            if (!empty(dbPrivs))
                for (var part : dbPrivs.split(";"))
                    allowed(
                            part.trim()
                                    .matches(
                                            "(?i)internal\\.(information_schema|mysql):\\s*Select_priv"));
            String target = "internal." + r.namespace() + "." + r.table();
            Set<String> targetCols = parseTargetColPrivs(rs.getString("ColPrivs"), target);
            allowed(targetCols != null && targetCols.equals(Set.copyOf(r.columns())));
            allowed(!rs.next());
        }
    }

    private static void verifyNativeIsolation(
            Connection c, Statement st, StateStore.Principal p, StateStore.Release r)
            throws SQLException {
        String scopeCol = r.effectiveScopeColumn();
        allowed(scopeCol != null && !"*".equals(p.region()));
        id(scopeCol);
        boolean restrictive = false;
        boolean policyChecked = false;
        try (var rs = st.executeQuery("SHOW ROW POLICY")) {
            policyChecked = true;
            while (rs.next()) {
                if (!r.namespace().equals(rs.getString("Database"))
                        || !r.table().equals(rs.getString("Table"))) continue;
                if (!p.login().equals(normalizeUser(rs.getString("User")))) continue;
                String expr =
                        Objects.toString(rs.getString("WherePredicate"), "")
                                .replace("\u0060", "")
                                .trim();
                if ("RESTRICTIVE".equalsIgnoreCase(rs.getString("FilterType"))
                        && (expr.equals(scopeCol + " = '" + p.region() + "'")
                                || expr.equals("(" + scopeCol + " = '" + p.region() + "')")))
                    restrictive = true;
            }
        } catch (SQLException e) {
            // Doris 3.x requires ADMIN privilege for SHOW ROW POLICY; non-admin users fall back to
            // the live negative probe below.
            if (!isAccessDenied(e)) throw e;
        }
        if (policyChecked) allowed(restrictive);

        String quotedScope = "\u0060" + scopeCol + "\u0060";
        String sql =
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
        try (var probe = c.prepareStatement(sql)) {
            probe.setQueryTimeout(10);
            probe.setString(1, p.region());
            try (var rs = probe.executeQuery()) {
                allowed(!rs.next());
            }
        }
    }

    @Override
    public void verify(Connection c, Access access) throws SQLException {
        var p = access.principal();
        var r = access.release();
        allowed(
                !p.compat()
                        && !Set.of("root", "admin").contains(p.login().toLowerCase(Locale.ROOT))
                        && access.source().database().equals(r.namespace())
                        && r.primaryKey() == null);
        try (var st = c.createStatement()) {
            st.setQueryTimeout(10);
            verifyIdentity(st, p);
            verifyGrants(st, r);
            verifyNativeIsolation(c, st, p, r);
        }
    }

    @Override
    public Map<String, Object> lineage(Connection c, StateStore.Source src, String db)
            throws SQLException {
        String targetDb = (db == null || db.isBlank()) ? src.database() : db;
        Problem.require(
                targetDb != null && targetDb.matches("[A-Za-z_][A-Za-z_0-9-]{0,62}"),
                "INVALID_IDENTIFIER");
        var graph = new LineageGraph(kind(), targetDb);
        var mvNodes = new HashSet<String>();
        try (var st = c.createStatement()) {
            st.setQueryTimeout(10);
            try (var rs =
                    st.executeQuery(
                            "SELECT Name, State, RefreshState, SyncWithBaseTables, RefreshInfo, QuerySql"
                                    + " FROM mv_infos('database'='"
                                    + targetDb
                                    + "') LIMIT 500")) {
                while (rs.next()) {
                    String name = rs.getString("Name");
                    if (name == null || name.isBlank()) continue;
                    String nodeId = targetDb + "." + name;
                    mvNodes.add(nodeId);
                    String status =
                            Objects.toString(rs.getString("State"), "UNKNOWN")
                                    + "/"
                                    + Objects.toString(rs.getString("RefreshState"), "UNKNOWN");
                    graph.addNode(
                            nodeId,
                            targetDb,
                            name,
                            "MATERIALIZED_VIEW",
                            status,
                            rs.getString("RefreshInfo"),
                            rs.getString("SyncWithBaseTables"));
                    for (String ref :
                            LineageGraph.extractSqlTableRefs(rs.getString("QuerySql"), targetDb)) {
                        graph.addEdge(ref, nodeId, "MV_SOURCE");
                    }
                }
            }
        } catch (SQLException ignored) {
            // Older Doris clusters or restricted roles fall back to VIEWS + TABLES metadata.
        }
        MysqlUrl.loadInfoSchemaTables(c, targetDb, graph);
        MysqlUrl.loadViewDefinitions(c, targetDb, graph, mvNodes);
        return graph.build();
    }
}
