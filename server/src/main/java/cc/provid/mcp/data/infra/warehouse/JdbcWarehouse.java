package cc.provid.mcp.data.infra.warehouse;

import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.application.QueryTask;
import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Cursor;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.DialectRegistry;
import cc.provid.mcp.data.core.spi.JdbcDialect;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;

import com.zaxxer.hikari.*;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;

@Component
public final class JdbcWarehouse implements WarehouseAdapter, AutoCloseable {
    private static final BigInteger MAX_SAFE_JS_INT = BigInteger.valueOf(9007199254740991L);
    private static final BigInteger MIN_SAFE_JS_INT = BigInteger.valueOf(-9007199254740991L);

    private final StateStore store;
    private final DialectRegistry dialects;
    private final Map<PoolKey, HikariDataSource> pools = new HashMap<>();
    private final Set<Statement> running = ConcurrentHashMap.newKeySet();
    private final Semaphore inspections = new Semaphore(4);
    private final Map<Thread, PoolKey> admitted = new HashMap<>();
    private final Semaphore slots = new Semaphore(16, true);

    private record PoolKey(String service, long revision, String principal, long version) {}

    @Autowired
    public JdbcWarehouse(StateStore store, DialectRegistry dialects) {
        this.store = store;
        this.dialects = dialects;
    }

    public JdbcWarehouse(StateStore store) {
        this(store, DialectRegistry.defaults());
    }

    private synchronized void admit(Access a) {
        String service = a.principal().service();
        if (admitted.size() >= 64
                || admitted.values().stream().filter(k -> k.service().equals(service)).count() >= 32
                || admitted.values().stream()
                                .filter(k -> k.principal().equals(a.principalId()))
                                .count()
                        >= 12) throw new Problem(429, "QUEUE_FULL");
        admitted.put(
                Thread.currentThread(),
                new PoolKey(
                        service, a.source().version(), a.principalId(), a.principal().version()));
    }

    private boolean atCapacity(String service) {
        return pools.size() >= 32
                || pools.keySet().stream().filter(k -> k.service().equals(service)).count() >= 8;
    }

    private synchronized HikariDataSource pool(Access access, JdbcDialect dialect) {
        Source src = access.source();
        Principal p = access.principal();
        var key = new PoolKey(p.service(), src.version(), access.principalId(), p.version());
        if (pools.containsKey(key)) return pools.get(key);
        if (atCapacity(p.service())) {
            pools.entrySet()
                    .removeIf(
                            entry -> {
                                if (entry.getValue().getHikariPoolMXBean().getTotalConnections()
                                        != 0) return false;
                                entry.getValue().close();
                                return true;
                            });
        }
        if (atCapacity(p.service())) throw new Problem(429, "POOL_LIMIT");
        var config = new HikariConfig();
        config.setJdbcUrl(dialect.jdbcUrl(src));
        config.setReadOnly(true);
        if (dialect.connectionInitSql() != null)
            config.setConnectionInitSql(dialect.connectionInitSql());
        config.setUsername(p.login());
        config.setPassword(p.password());
        config.setMinimumIdle(0);
        config.setMaximumPoolSize(3);
        config.setConnectionTimeout(22000);
        config.setIdleTimeout(60000);
        config.setInitializationFailTimeout(-1);
        var pool = new HikariDataSource(config);
        pools.put(key, pool);
        return pool;
    }

    @FunctionalInterface
    private interface SqlCall<T> {
        T apply(Connection c, JdbcDialect dialect) throws SQLException;
    }

    private <T> T withInspectionConnection(
            Source src, String login, String password, SqlCall<T> action) {
        var dialect = dialects.require(src.kind());
        if (!inspections.tryAcquire()) throw new Problem(429, "INSPECTION_LIMIT");
        try (var c = DriverManager.getConnection(dialect.jdbcUrl(src), login, password)) {
            return action.apply(c, dialect);
        } catch (SQLException e) {
            throw new Problem(503, "WAREHOUSE_UNAVAILABLE");
        } finally {
            inspections.release();
        }
    }

    @Override
    public Map<String, Object> inspect(Source src, String login, String password) {
        return withInspectionConnection(src, login, password, (c, d) -> d.inspect(c, src));
    }

    @Override
    public Map<String, Object> lineage(Source src, String login, String password, String db) {
        return withInspectionConnection(src, login, password, (c, d) -> d.lineage(c, src, db));
    }

    @Override
    public void verify(Access access) {
        var dialect = dialects.require(access.source().kind());
        try (Connection c = pool(access, dialect).getConnection()) {
            dialect.verify(c, access);
        } catch (SQLException e) {
            throw new Problem(503, "VERIFICATION_FAILED");
        }
    }

    @Override
    public String isolationMode(Access access) {
        return dialects.require(access.source().kind()).isolationMode(access);
    }

    private static Object value(ResultSet rs, ResultSetMetaData meta, int i) throws SQLException {
        Object value = rs.getObject(i);
        if (value == null) return null;
        if (value instanceof Timestamp t)
            return meta.getColumnTypeName(i).equalsIgnoreCase("timestamptz")
                    ? t.toInstant().toString()
                    : t.toLocalDateTime().toString();
        if (value instanceof OffsetDateTime odt) return odt.toInstant().toString();
        if (value instanceof LocalDateTime ldt) return ldt.toString();
        if (value instanceof LocalDate ld) return ld.toString();
        if (value instanceof java.util.Date) return rs.getString(i);
        if (value instanceof Long n && (n > 9007199254740991L || n < -9007199254740991L))
            return n.toString();
        if (value instanceof BigInteger bi
                && (bi.compareTo(MAX_SAFE_JS_INT) > 0 || bi.compareTo(MIN_SAFE_JS_INT) < 0))
            return bi.toString();
        if (value instanceof BigDecimal n && n.precision() > 15) return n.toPlainString();
        return value;
    }

    @Override
    public Page execute(Access a, QueryPlan plan) {
        var dialect = dialects.require(a.source().kind());
        admit(a);
        boolean acquired = false;
        try {
            acquired = slots.tryAcquire(5, TimeUnit.SECONDS);
            if (!acquired) throw new Problem(429, "QUEUE_TIMEOUT");
            var bound = plan.compile(a.release(), a.principal(), dialect.sqlSyntax());
            try (var c = pool(a, dialect).getConnection()) {
                QueryTask.attach(c, dialect);
                dialect.prepareSession(c, a, plan);
                store.readCatalog(
                        (s, cat) -> {
                            a.recheck(s, cat);
                            return null;
                        });
                dialect.verify(c, a);
                try (PreparedStatement st = c.prepareStatement(bound.sql())) {
                    if ("postgres".equals(dialect.kind())) st.setFetchSize(64);
                    st.setQueryTimeout(15);
                    for (int i = 0; i < bound.values().size(); i++)
                        dialect.bindParameter(st, i + 1, bound.values().get(i));
                    running.add(st);
                    try {
                        store.readCatalog(
                                (s, cat) -> {
                                    a.recheck(s, cat);
                                    return null;
                                });
                        try (var rs = st.executeQuery()) {
                            var rows = new ArrayList<Map<String, Object>>();
                            var meta = rs.getMetaData();
                            long bytes = 0;
                            while (rs.next()) {
                                Map<String, Object> row = new LinkedHashMap<>();
                                for (int i = 1; i <= meta.getColumnCount(); i++)
                                    row.put(meta.getColumnLabel(i), value(rs, meta, i));
                                try {
                                    bytes += StateStore.JSON.writeValueAsBytes(row).length;
                                } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                                    throw new Problem(500, "RESULT_ENCODING_FAILED");
                                }
                                require(bytes <= 2_000_000, "RESULT_TOO_LARGE");
                                rows.add(row);
                            }
                            String stamp = null;
                            if (dialect.supportsCursorPagination()
                                    && Cursor.stable(a, plan)
                                    && (rows.size() > plan.limit() || plan.after() != null)) {
                                stamp = dialect.batchFingerprint(c, a);
                                require(
                                        plan.after() == null
                                                || Objects.equals(stamp, plan.after().batch()),
                                        "BATCH_CHANGED");
                            }
                            return new Page(rows, stamp);
                        }
                    } finally {
                        running.remove(st);
                    }
                }
            } catch (SQLException e) {
                if (dialect.isTimeout(e)) throw new Problem(504, "QUERY_TIMEOUT");
                throw new Problem(503, "WAREHOUSE_UNAVAILABLE");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Problem(503, "CANCELLED");
        } finally {
            QueryTask.attach(null, null);
            if (acquired) slots.release();
            synchronized (this) {
                admitted.remove(Thread.currentThread());
            }
        }
    }

    @Override
    public synchronized Map<String, Integer> stats() {
        return Map.of(
                "pools", pools.size(), "running", running.size(), "admitted", admitted.size());
    }

    @Override
    public void cancel(String user) {
        QueryTask.revoke(user);
    }

    @Override
    public synchronized void invalidate(String service, String principal) {
        pools.entrySet()
                .removeIf(
                        entry -> {
                            var key = entry.getKey();
                            if (!key.service().equals(service)
                                    || (principal != null && !key.principal().equals(principal)))
                                return false;
                            entry.getValue().close();
                            return true;
                        });
    }

    @Override
    public synchronized void close() {
        pools.values().forEach(HikariDataSource::close);
        pools.clear();
    }
}
