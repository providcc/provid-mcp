package cc.provid.mcp.data.infra.warehouse.postgres;

import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.allowed;
import static cc.provid.mcp.platform.Problem.id;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.JdbcDialect;
import cc.provid.mcp.data.core.spi.LineageGraph;

import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.*;

@Component
public final class PostgresDialect implements JdbcDialect {
    @Override
    public String kind() {
        return "postgres";
    }

    @Override
    public String displayName() {
        return "PostgreSQL";
    }

    @Override
    public boolean supportsNativeRls() {
        return true;
    }

    @Override
    public boolean supportsManagedPolicy() {
        return true;
    }

    @Override
    public boolean supportsCursorPagination() {
        return true;
    }

    @Override
    public QueryPlan.SqlSyntax sqlSyntax() {
        return QueryPlan.SqlSyntax.POSTGRES;
    }

    @Override
    public String connectionInitSql() {
        return "SET statement_timeout = '15s'";
    }

    @Override
    public String jdbcUrl(StateStore.Source src) {
        String tls =
                src.host().equals("127.0.0.1")
                        ? ""
                        : "&sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&channelBinding=require";
        return "jdbc:postgresql://"
                + src.host()
                + ":"
                + src.port()
                + "/"
                + src.database()
                + "?connectTimeout=12&socketTimeout=20"
                + tls;
    }

    @Override
    public void prepareSession(Connection c, Access access, QueryPlan plan) throws SQLException {
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        c.setAutoCommit(false);
        try (var tz =
                c.prepareStatement(
                        "SELECT set_config('TimeZone',?,true),"
                                + "set_config('statement_timeout','15000',true)")) {
            tz.setString(
                    1, plan.metrics().isEmpty() ? "UTC" : plan.metrics().getFirst().timeZone());
            tz.execute();
        }
    }

    @Override
    public void bindParameter(PreparedStatement st, int index, Object value) throws SQLException {
        if (value instanceof String v) st.setObject(index, v, Types.OTHER);
        else st.setObject(index, value);
    }

    @Override
    public void cancel(Connection c) throws SQLException {
        if (c.isWrapperFor(org.postgresql.PGConnection.class))
            c.unwrap(org.postgresql.PGConnection.class).cancelQuery();
        else c.abort(Thread::startVirtualThread);
    }

    @Override
    public boolean isTimeout(SQLException e) {
        return "57014".equals(e.getSQLState());
    }

    @Override
    public Map<String, Object> inspect(Connection c, StateStore.Source src) throws SQLException {
        c.setReadOnly(true);
        var items = new ArrayList<Map<String, Object>>();
        try (var st = c.createStatement()) {
            st.setQueryTimeout(10);
            try (var rs =
                    st.executeQuery(
                            """
SELECT n.nspname,c.relname,c.relkind,a.attname,format_type(a.atttypid,a.atttypmod),
       col_description(c.oid,a.attnum),
       EXISTS(SELECT 1 FROM pg_index i WHERE i.indrelid=c.oid AND i.indisprimary AND a.attnum=ANY(i.indkey)),
       c.relrowsecurity, CASE WHEN c.relkind='m' THEN
       CASE WHEN c.relispopulated THEN 'POPULATED' ELSE 'UNPOPULATED' END ELSE 'N/A' END
FROM pg_namespace n JOIN pg_class c ON n.oid=c.relnamespace
JOIN pg_attribute a ON a.attrelid=c.oid
WHERE c.relkind IN ('r','v','m','p') AND a.attnum>0 AND NOT a.attisdropped
  AND n.nspname NOT LIKE 'pg_%' AND n.nspname<>'information_schema'
  AND has_schema_privilege(n.oid,'USAGE') AND has_column_privilege(c.oid,a.attnum,'SELECT')
ORDER BY n.nspname,c.relname,a.attnum LIMIT 1001
""")) {
                while (rs.next())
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
                                    rs.getBoolean(7),
                                    "rls",
                                    rs.getBoolean(8),
                                    "refresh",
                                    rs.getString(9)));
            }
        }
        return Map.of(
                "version",
                c.getMetaData().getDatabaseProductVersion(),
                "identity",
                c.getMetaData().getUserName(),
                "columns",
                items.subList(0, Math.min(1000, items.size())),
                "truncated",
                items.size() > 1000);
    }

    // Narrow certification profile: a base table, scope column equality and explicit columns.
    void verifyPolicy(Connection c, Access a) throws SQLException {
        var r = a.release();
        String scopeCol = r.effectiveScopeColumn();
        allowed(scopeCol != null && !"*".equals(a.principal().region()));
        id(scopeCol);
        try (var st =
                c.prepareStatement(
                        """
SELECT current_user, row_security_active(c.oid), p.qual, p.permissive,
       has_table_privilege(c.oid,'SELECT'), c.relkind, c.relowner = u.oid
FROM pg_class c JOIN pg_namespace n ON c.relnamespace=n.oid
JOIN pg_roles u ON u.rolname=current_user
JOIN pg_policies p ON p.schemaname=n.nspname AND p.tablename=c.relname
WHERE n.nspname=? AND c.relname=? AND NOT u.rolsuper AND NOT u.rolbypassrls
AND NOT has_table_privilege(c.oid,'INSERT,UPDATE,DELETE,TRUNCATE')
AND NOT has_any_column_privilege(c.oid,'INSERT,UPDATE')
AND p.cmd IN ('SELECT','ALL')
AND EXISTS (SELECT 1 FROM unnest(p.roles) role_name
            WHERE CASE WHEN role_name='public' THEN true ELSE pg_has_role(role_name,'MEMBER') END)
""")) {
            st.setQueryTimeout(15);
            st.setString(1, r.namespace());
            st.setString(2, r.table());
            try (var row = st.executeQuery()) {
                allowed(
                        row.next()
                                && a.principal().login().equals(row.getString(1))
                                && row.getBoolean(2)
                                && Set.of(
                                                "(("
                                                        + scopeCol
                                                        + ")::text = '"
                                                        + a.principal().region()
                                                        + "'::text)",
                                                "("
                                                        + scopeCol
                                                        + " = '"
                                                        + a.principal().region()
                                                        + "'::text)")
                                        .contains(row.getString(3))
                                && "PERMISSIVE".equals(row.getString(4))
                                && !row.getBoolean(5)
                                && "r".equals(row.getString(6))
                                && !row.getBoolean(7)
                                && !row.next());
            }
        }
        try (var st =
                c.prepareStatement(
                        """
SELECT attname FROM pg_attribute WHERE attrelid=to_regclass(?) AND attnum>0 AND NOT attisdropped
AND has_column_privilege(attrelid,attnum,'SELECT')
""")) {
            st.setQueryTimeout(15);
            st.setString(1, "\"" + r.namespace() + "\".\"" + r.table() + "\"");
            var visible = new HashSet<String>();
            try (var rs = st.executeQuery()) {
                while (rs.next()) visible.add(rs.getString(1));
            }
            allowed(visible.equals(Set.copyOf(r.columns())));
        }
        if (r.primaryKey() != null) {
            try (var pk =
                    c.prepareStatement(
                            """
SELECT a.attname FROM pg_index i JOIN pg_attribute a ON a.attrelid=i.indrelid
AND a.attnum=i.indkey[0] WHERE i.indrelid=to_regclass(?) AND i.indisprimary
AND i.indnkeyatts=1 AND a.atttypid IN ('int2'::regtype,'int4'::regtype,'int8'::regtype)
""")) {
                pk.setString(1, "\"" + r.namespace() + "\".\"" + r.table() + "\"");
                try (var rs = pk.executeQuery()) {
                    allowed(rs.next() && r.primaryKey().equals(rs.getString(1)));
                }
            }
        }
    }

    @Override
    public void verify(Connection c, Access access) throws SQLException {
        verifyPolicy(c, access);
        var r = access.release();
        String scopeCol = id(r.effectiveScopeColumn());
        String table = "\"" + r.namespace() + "\".\"" + r.table() + "\"";
        try (var st =
                c.prepareStatement(
                        "SELECT EXISTS(SELECT 1 FROM "
                                + table
                                + " WHERE \""
                                + scopeCol
                                + "\" IS DISTINCT FROM ?)")) {
            st.setQueryTimeout(10);
            st.setString(1, access.principal().region());
            try (var rs = st.executeQuery()) {
                allowed(rs.next() && !rs.getBoolean(1));
            }
        }
    }

    @Override
    public String batchFingerprint(Connection c, Access a) throws SQLException {
        var r = a.release();
        String scopeCol = id(r.effectiveScopeColumn());
        String cols = String.join(",", r.columns().stream().map(k -> "\"" + id(k) + "\"").toList());
        String sql =
                "SELECT count(*),bit_xor(hashtextextended(ROW("
                        + cols
                        + ")::text,0)) FROM \""
                        + id(r.namespace())
                        + "\".\""
                        + id(r.table())
                        + "\" WHERE \""
                        + scopeCol
                        + "\"=?";
        try (var st = c.prepareStatement(sql)) {
            st.setString(1, a.principal().region());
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
        String targetDb = (db == null || db.isBlank() || "*".equals(db)) ? "*" : id(db);
        var graph = new LineageGraph(kind(), targetDb);
        try (var st =
                c.prepareStatement(
                        """
SELECT n.nspname, c.relname, c.relkind,
       CASE WHEN c.relkind = 'm' THEN
           CASE WHEN c.relispopulated THEN 'POPULATED' ELSE 'UNPOPULATED' END
       ELSE 'ACTIVE' END
FROM pg_namespace n
JOIN pg_class c ON n.oid = c.relnamespace
WHERE c.relkind IN ('r','v','m','p','f')
  AND n.nspname NOT LIKE 'pg_%' AND n.nspname <> 'information_schema'
  AND has_schema_privilege(n.oid, 'USAGE')
  AND (? = '*' OR n.nspname = ?)
ORDER BY n.nspname, c.relname LIMIT ?
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setString(2, targetDb);
            st.setInt(3, LineageGraph.MAX_NODES + 1);
            int count = 0;
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    count++;
                    if (count > LineageGraph.MAX_NODES) {
                        graph.markTruncated(true);
                        break;
                    }
                    String schema = rs.getString(1);
                    String table = rs.getString(2);
                    graph.addNode(
                            schema + "." + table,
                            schema,
                            table,
                            pgNodeKind(rs.getString(3)),
                            rs.getString(4),
                            null,
                            null);
                }
            }
        }
        // Compiler-verified VIEW / MATERIALIZED VIEW dependencies from pg_depend + pg_rewrite
        try (var st =
                c.prepareStatement(
                        """
SELECT DISTINCT sn.nspname, sc.relname, sc.relkind,
       tn.nspname, tc.relname, tc.relkind
FROM pg_depend d
JOIN pg_rewrite rw ON rw.oid = d.objid
JOIN pg_class tc ON tc.oid = rw.ev_class
JOIN pg_namespace tn ON tn.oid = tc.relnamespace
JOIN pg_class sc ON sc.oid = d.refobjid
JOIN pg_namespace sn ON sn.oid = sc.relnamespace
WHERE d.classid = 'pg_rewrite'::regclass
  AND d.refclassid = 'pg_class'::regclass
  AND d.deptype = 'n'
  AND tc.oid <> sc.oid
  AND tc.relkind IN ('v','m')
  AND sc.relkind IN ('r','v','m','p','f')
  AND tn.nspname NOT LIKE 'pg_%' AND tn.nspname <> 'information_schema'
  AND sn.nspname NOT LIKE 'pg_%' AND sn.nspname <> 'information_schema'
  AND (? = '*' OR tn.nspname = ? OR sn.nspname = ?)
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setString(2, targetDb);
            st.setString(3, targetDb);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String fromId = ensurePgEndpoint(graph, rs.getString(1), rs.getString(2), rs.getString(3));
                    String toId = ensurePgEndpoint(graph, rs.getString(4), rs.getString(5), rs.getString(6));
                    String rel = "m".equals(rs.getString(6)) ? "MV_SOURCE" : "VIEW_SOURCE";
                    graph.addEdge(fromId, toId, rel);
                }
            }
        }
        // Declarative / inherited partitions
        try (var st =
                c.prepareStatement(
                        """
SELECT cn.nspname, cc.relname, cc.relkind,
       pn.nspname, pc.relname, pc.relkind
FROM pg_inherits i
JOIN pg_class pc ON pc.oid = i.inhparent
JOIN pg_namespace pn ON pn.oid = pc.relnamespace
JOIN pg_class cc ON cc.oid = i.inhrelid
JOIN pg_namespace cn ON cn.oid = cc.relnamespace
WHERE pn.nspname NOT LIKE 'pg_%' AND pn.nspname <> 'information_schema'
  AND (? = '*' OR pn.nspname = ? OR cn.nspname = ?)
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setString(2, targetDb);
            st.setString(3, targetDb);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String child = ensurePgEndpoint(graph, rs.getString(1), rs.getString(2), rs.getString(3));
                    String parent = ensurePgEndpoint(graph, rs.getString(4), rs.getString(5), rs.getString(6));
                    graph.addEdge(child, parent, "PARTITION_OF");
                }
            }
        }
        // Foreign-key references (referenced parent -> referencing table)
        try (var st =
                c.prepareStatement(
                        """
SELECT DISTINCT rn.nspname, rc.relname, rc.relkind,
       cn.nspname, cc.relname, cc.relkind
FROM pg_constraint f
JOIN pg_class cc ON cc.oid = f.conrelid
JOIN pg_namespace cn ON cn.oid = cc.relnamespace
JOIN pg_class rc ON rc.oid = f.confrelid
JOIN pg_namespace rn ON rn.oid = rc.relnamespace
WHERE f.contype = 'f'
  AND cc.oid <> rc.oid
  AND cn.nspname NOT LIKE 'pg_%' AND cn.nspname <> 'information_schema'
  AND rn.nspname NOT LIKE 'pg_%' AND rn.nspname <> 'information_schema'
  AND (? = '*' OR cn.nspname = ? OR rn.nspname = ?)
""")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setString(2, targetDb);
            st.setString(3, targetDb);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String refId = ensurePgEndpoint(graph, rs.getString(1), rs.getString(2), rs.getString(3));
                    String childId = ensurePgEndpoint(graph, rs.getString(4), rs.getString(5), rs.getString(6));
                    graph.addEdge(refId, childId, "FK_REF");
                }
            }
        }
        return graph.build();
    }

    private static String ensurePgEndpoint(
            LineageGraph graph, String schema, String table, String relkind) {
        String id = schema + "." + table;
        if (!graph.hasNode(id))
            graph.addNode(id, schema, table, pgNodeKind(relkind), "ACTIVE", null, null);
        return id;
    }

    private static String pgNodeKind(String relkind) {
        return switch (relkind == null ? "" : relkind) {
            case "v" -> "VIEW";
            case "m" -> "MATERIALIZED_VIEW";
            case "p" -> "PARTITIONED_TABLE";
            case "f" -> "FOREIGN_TABLE";
            default -> "BASE_TABLE";
        };
    }
}
