package cc.provid.mcp.data.infra.warehouse.postgres;

import static cc.provid.mcp.platform.Problem.id;
import static cc.provid.mcp.platform.Problem.require;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.spi.ManagedPolicyGateway;

import org.springframework.stereotype.Component;

import java.sql.*;
import java.util.*;

@Component
public final class PostgresPolicyGateway implements ManagedPolicyGateway {
    private final PostgresDialect dialect;

    public PostgresPolicyGateway(PostgresDialect dialect) {
        this.dialect = dialect;
    }

    private static void changeColumns(
            Statement st, String table, String login, List<String> columns, boolean grant)
            throws SQLException {
        if (columns.isEmpty()) return;
        String fields = String.join(",", columns.stream().map(x -> "\"" + id(x) + "\"").toList());
        st.execute(
                (grant ? "GRANT" : "REVOKE")
                        + " SELECT ("
                        + fields
                        + ") ON "
                        + table
                        + (grant ? " TO " : " FROM ")
                        + "\""
                        + id(login)
                        + "\"");
    }

    @Override
    public void inspectOrApply(
            Access a,
            String region,
            List<String> columns,
            List<String> grant,
            List<String> revoke,
            boolean apply,
            String manager,
            String password) {
        var p = a.principal();
        var r = a.release();
        String policy = "datamcp_" + id(p.login());
        String table = "\"" + id(r.namespace()) + "\".\"" + id(r.table()) + "\"";
        try (var c = DriverManager.getConnection(dialect.jdbcUrl(a.source()), manager, password)) {
            c.setAutoCommit(false);
            try (var st = c.createStatement()) {
                st.execute("SET LOCAL lock_timeout='2s'");
                st.execute("SET LOCAL statement_timeout='8s'");
                if (apply) st.execute("LOCK TABLE " + table + " IN ACCESS EXCLUSIVE MODE");
                String actual;
                try (var query =
                        c.prepareStatement(
                                """
SELECT qual FROM pg_policies WHERE schemaname=? AND tablename=? AND policyname=?
AND roles=ARRAY[?::name] AND cmd='SELECT' AND permissive='PERMISSIVE'
""")) {
                    query.setString(1, r.namespace());
                    query.setString(2, r.table());
                    query.setString(3, policy);
                    query.setString(4, p.login());
                    try (var rows = query.executeQuery()) {
                        require(rows.next(), "POLICY_CONFLICT");
                        actual = rows.getString(1);
                    }
                }
                var actualColumns = new TreeSet<String>();
                try (var q =
                        c.prepareStatement(
                                """
SELECT a.attname,has_column_privilege(?,a.attrelid,a.attnum,'SELECT'),
    EXISTS(SELECT 1 FROM aclexplode(a.attacl) x WHERE x.grantor=current_user::regrole
        AND x.grantee=?::regrole AND x.privilege_type='SELECT' AND NOT x.is_grantable)
FROM pg_attribute a JOIN pg_class t ON a.attrelid=t.oid
WHERE a.attrelid=to_regclass(?) AND a.attnum>0 AND NOT a.attisdropped
  AND t.relkind='r' AND t.relrowsecurity AND t.relowner=current_user::regrole
""")) {
                    q.setString(1, p.login());
                    q.setString(2, "\"" + id(p.login()) + "\"");
                    q.setString(3, table);
                    try (var rows = q.executeQuery()) {
                        while (rows.next()) {
                            require(rows.getBoolean(2) == rows.getBoolean(3), "NON_MANAGED_GRANT");
                            if (rows.getBoolean(2)) actualColumns.add(rows.getString(1));
                        }
                    }
                }
                String scopeCol = id(r.effectiveScopeColumn());
                String wanted = "((" + scopeCol + ")::text = '" + id(region) + "'::text)";
                String before = "((" + scopeCol + ")::text = '" + id(p.region()) + "'::text)";
                boolean original =
                        before.equals(actual)
                                && actualColumns.equals(Set.copyOf(p.visible(r).columns()));
                boolean applied =
                        wanted.equals(actual) && actualColumns.equals(Set.copyOf(columns));
                require(original || (apply && applied), "POLICY_DRIFT");
                if (apply && !applied) {
                    changeColumns(st, table, p.login(), revoke, false);
                    if (!wanted.equals(actual))
                        st.execute(
                                "ALTER POLICY \""
                                        + policy
                                        + "\" ON "
                                        + table
                                        + " USING (\""
                                        + scopeCol
                                        + "\" = '"
                                        + id(region)
                                        + "')");
                    changeColumns(st, table, p.login(), grant, true);
                }
                c.commit();
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new Problem(503, "POLICY_UNAVAILABLE");
        }
    }
}
