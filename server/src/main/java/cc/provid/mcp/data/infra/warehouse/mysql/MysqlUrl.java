package cc.provid.mcp.data.infra.warehouse.mysql;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.LineageGraph;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;

public final class MysqlUrl {
    private static final boolean MARIADB_DRIVER = hasClass("org.mariadb.jdbc.Driver");

    private MysqlUrl() {}

    private static boolean hasClass(String name) {
        try {
            Class.forName(name, false, MysqlUrl.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    static boolean isInternalHost(String host) {
        if (host == null || host.isBlank()) return false;
        if ("127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host))
            return true;
        if (!host.contains(".")) return true; // Single-label Docker/Compose service hostnames
        if (host.startsWith("10.") || host.startsWith("192.168.")) return true;
        if (host.startsWith("172.")) {
            String[] parts = host.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    public static String build(StateStore.Source src) {
        boolean internal = isInternalHost(src.host());
        if (MARIADB_DRIVER) {
            return "jdbc:mariadb://"
                    + src.host()
                    + ":"
                    + src.port()
                    + "/"
                    + src.database()
                    + "?connectTimeout=6000&socketTimeout=20000&allowLocalInfile=false&allowMultiQueries=false"
                    + (internal ? "&allowPublicKeyRetrieval=true" : "&sslMode=verify-full");
        }
        return "jdbc:mysql://"
                + src.host()
                + ":"
                + src.port()
                + "/"
                + src.database()
                + "?connectTimeout=6000&socketTimeout=20000&allowLoadLocalInfile=false&allowMultiQueries=false"
                + (internal ? "&allowPublicKeyRetrieval=true" : "&sslMode=VERIFY_IDENTITY");
    }

    /** Applies the query's metric time zone as a numeric session offset for MySQL/Doris protocols. */
    public static void applyTimeZone(Connection c, QueryPlan plan) {
        String zone = plan.metrics().isEmpty() ? "UTC" : plan.metrics().getFirst().timeZone();
        String offset;
        try {
            offset =
                    "UTC".equals(zone)
                            ? "+00:00"
                            : ZoneId.of(zone).getRules().getOffset(Instant.now()).getId();
        } catch (DateTimeException e) {
            throw new Problem(400, "UNSUPPORTED_TIMEZONE");
        }
        try (var tz = c.prepareStatement("SET time_zone = ?")) {
            tz.setString(1, "Z".equals(offset) ? "+00:00" : offset);
            tz.execute();
        } catch (SQLException e) {
            throw new Problem(400, "UNSUPPORTED_TIMEZONE");
        }
    }

    /** Populates {@link LineageGraph} nodes from {@code information_schema.TABLES}. */
    public static void loadInfoSchemaTables(Connection c, String targetDb, LineageGraph graph)
            throws SQLException {
        try (var st =
                c.prepareStatement(
                        "SELECT TABLE_SCHEMA, TABLE_NAME, TABLE_TYPE FROM information_schema.TABLES"
                                + " WHERE TABLE_SCHEMA=? ORDER BY TABLE_NAME LIMIT ?")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setInt(2, LineageGraph.MAX_NODES + 1);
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
                    String rawType = rs.getString(3);
                    String kind =
                            switch (rawType == null ? "" : rawType.toUpperCase(Locale.ROOT)) {
                                case "VIEW" -> "VIEW";
                                case "MATERIALIZED VIEW" -> "MATERIALIZED_VIEW";
                                default -> "BASE_TABLE";
                            };
                    graph.addNode(schema + "." + table, schema, table, kind, "ACTIVE", null, null);
                }
            }
        }
    }

    /** Parses {@code VIEW_DEFINITION} for views not already resolved via catalog metadata. */
    public static void loadViewDefinitions(
            Connection c, String targetDb, LineageGraph graph, Set<String> skipViews) {
        try (var st =
                c.prepareStatement(
                        "SELECT TABLE_SCHEMA, TABLE_NAME, VIEW_DEFINITION"
                                + " FROM information_schema.VIEWS WHERE TABLE_SCHEMA=? LIMIT ?")) {
            st.setQueryTimeout(10);
            st.setString(1, targetDb);
            st.setInt(2, LineageGraph.MAX_NODES);
            try (var rs = st.executeQuery()) {
                while (rs.next()) {
                    String schema = rs.getString(1);
                    String table = rs.getString(2);
                    String viewId = schema + "." + table;
                    if (skipViews.contains(viewId)) continue;
                    graph.addNode(viewId, schema, table, "VIEW", "ACTIVE", null, null);
                    String sql = rs.getString(3);
                    if (sql == null || sql.isBlank()) continue;
                    for (String upstream : LineageGraph.extractSqlTableRefs(sql, targetDb)) {
                        graph.addEdge(upstream, viewId, "VIEW_SOURCE");
                    }
                }
            }
        } catch (SQLException ignored) {
            // Views without SHOW VIEW privilege may expose empty metadata; skip gracefully.
        }
    }
}
