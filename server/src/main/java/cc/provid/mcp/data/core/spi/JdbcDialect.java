package cc.provid.mcp.data.core.spi;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;

// Extensibility SPI for JDBC warehouse/database adapters.
public interface JdbcDialect {
    String kind();

    default String displayName() {
        return kind();
    }

    default boolean supportsNativeRls() {
        return true;
    }

    default boolean supportsCompatMode() {
        return !supportsNativeRls();
    }

    default boolean supportsManagedPolicy() {
        return false;
    }

    default boolean supportsCursorPagination() {
        return false;
    }

    default QueryPlan.SqlSyntax sqlSyntax() {
        return QueryPlan.SqlSyntax.DORIS;
    }

    default String connectionInitSql() {
        return null;
    }

    String jdbcUrl(StateStore.Source source);

    default void prepareSession(Connection c, Access access, QueryPlan plan) throws SQLException {}

    default void bindParameter(PreparedStatement st, int index, Object value) throws SQLException {
        st.setObject(index, value);
    }

    default void cancel(Connection c) throws SQLException {
        c.abort(Thread::startVirtualThread);
    }

    Map<String, Object> inspect(Connection c, StateStore.Source source) throws SQLException;

    default Map<String, Object> lineage(Connection c, StateStore.Source source, String db)
            throws SQLException {
        return new LineageGraph(kind(), db == null || db.isBlank() ? source.database() : db).build();
    }

    void verify(Connection c, Access access) throws SQLException;

    default String batchFingerprint(Connection c, Access access) throws SQLException {
        return null;
    }

    default boolean isTimeout(SQLException e) {
        return false;
    }

    default String isolationMode(Access access) {
        return supportsNativeRls() ? "native_rls" : "platform_compat";
    }

    default Map<String, Object> capabilities() {
        return Map.of(
                "kind", kind(),
                "displayName", displayName(),
                "nativeRls", supportsNativeRls(),
                "compatMode", supportsCompatMode(),
                "managedPolicy", supportsManagedPolicy(),
                "cursorPagination", supportsCursorPagination());
    }
}
