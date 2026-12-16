package cc.provid.mcp.data.infra.state;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.data.core.StateStore;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Production SQLite control-plane & catalog store.
 *
 * <p>Keeps authentication, sources, principals and bindings in an encrypted compact control blob,
 * while releases, metrics, grants, full-text search (FTS5), audit events and lineage graphs live in
 * normalized indexed SQLite tables so 10,000+ datasets execute without full-state re-serialization.
 */
public final class SqliteStore extends LocalStore {
    private static final Set<String> ALERT_OUTCOMES =
            Set.of("QUERY_TIMEOUT", "WAREHOUSE_UNAVAILABLE", "QUEUE_FULL", "RESULT_TOO_LARGE");

    private final Connection db;
    private byte[] cachedControlJson;
    private final Map<String, String> digests = new HashMap<>();

    @JsonIgnoreProperties(ignoreUnknown = true)
    private static final class LegacyBlob {
        public Map<String, Release> releases = Map.of();
        public Map<String, List<String>> grants = Map.of();
    }

    public SqliteStore(Path path, Secrets secrets) throws Exception {
        super(secrets);
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        db = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement sql = db.createStatement()) {
            sql.execute("PRAGMA busy_timeout=10000");
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA synchronous=FULL");
            sql.execute("PRAGMA temp_store=MEMORY");
            sql.execute("PRAGMA cache_size=-65536");
            initSchema(sql);
            boolean create;
            try (ResultSet count = sql.executeQuery("SELECT COUNT(*) FROM state")) {
                create = !count.next() || count.getLong(1) == 0;
            }
            if (create) {
                State fresh = new State();
                byte[] json = JSON.writeValueAsBytes(fresh);
                persistControlBlob(secrets.seal(json));
                cachedControlJson = json;
            } else {
                byte[] plain = secrets.open(payload());
                State current = JSON.readValue(plain, State.class);
                if (current.format != 1) throw new IllegalStateException("Unknown format");
                LegacyBlob legacy = JSON.readValue(plain, LegacyBlob.class);
                boolean migrated = false;
                if ((legacy.releases != null && !legacy.releases.isEmpty())
                        || (legacy.grants != null && !legacy.grants.isEmpty())) {
                    migrateLegacy(legacy);
                    migrated = true;
                }
                if (!current.events.isEmpty()) {
                    insertAuditBatch(current.events);
                    current.events = new ArrayList<>();
                    migrated = true;
                }
                byte[] cleanJson = JSON.writeValueAsBytes(current);
                if (migrated) persistControlBlob(secrets.seal(cleanJson));
                cachedControlJson = cleanJson;
            }
        } catch (Exception e) {
            db.close();
            throw new IllegalStateException("Cannot open state. Check version and master key.", e);
        }
    }

    private static void initSchema(Statement sql) throws SQLException {
        sql.execute(
                "CREATE TABLE IF NOT EXISTS state (id INTEGER PRIMARY KEY CHECK(id=1), payload"
                        + " BLOB NOT NULL)");
        sql.execute(
                "CREATE TABLE IF NOT EXISTS audit (id TEXT PRIMARY KEY, stamp INTEGER NOT NULL,"
                        + " payload BLOB NOT NULL)");
        sql.execute("CREATE INDEX IF NOT EXISTS audit_time ON audit(stamp, id)");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS releases (
                    key TEXT PRIMARY KEY,
                    service TEXT NOT NULL,
                    dataset TEXT NOT NULL,
                    namespace TEXT NOT NULL,
                    tbl TEXT NOT NULL,
                    scope_column TEXT,
                    published INTEGER NOT NULL,
                    version INTEGER NOT NULL,
                    metric_count INTEGER NOT NULL,
                    primary_key TEXT,
                    data_version TEXT,
                    search_text TEXT NOT NULL,
                    payload BLOB NOT NULL
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS rel_svc_ns_tbl ON releases(service, namespace, tbl)");
        sql.execute("CREATE INDEX IF NOT EXISTS rel_svc_pub ON releases(service, published, dataset)");
        sql.execute("CREATE INDEX IF NOT EXISTS rel_ds ON releases(dataset)");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS release_upstreams (
                    service TEXT NOT NULL,
                    from_dataset TEXT NOT NULL,
                    to_dataset TEXT NOT NULL,
                    PRIMARY KEY(service, from_dataset, to_dataset)
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS rel_up_from ON release_upstreams(service, from_dataset)");
        sql.execute("CREATE INDEX IF NOT EXISTS rel_up_to ON release_upstreams(service, to_dataset)");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS release_metrics (
                    service TEXT NOT NULL,
                    dataset TEXT NOT NULL,
                    metric_id TEXT NOT NULL,
                    name TEXT,
                    func TEXT NOT NULL,
                    field TEXT NOT NULL,
                    denominator TEXT,
                    unit TEXT,
                    date_field TEXT,
                    grain TEXT NOT NULL,
                    complete_through TEXT,
                    denominator_through TEXT,
                    description TEXT,
                    time_zone TEXT,
                    currency TEXT,
                    search_text TEXT NOT NULL,
                    PRIMARY KEY(service, dataset, metric_id)
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS rm_svc_ds ON release_metrics(service, dataset)");
        sql.execute("CREATE INDEX IF NOT EXISTS rm_id_name ON release_metrics(metric_id, name)");
        sql.execute(
                "CREATE VIRTUAL TABLE IF NOT EXISTS catalog_fts USING fts5(key UNINDEXED, service"
                        + " UNINDEXED, body, tokenize='trigram')");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS grant_entries (
                    binding TEXT NOT NULL,
                    service TEXT NOT NULL,
                    dataset TEXT NOT NULL,
                    PRIMARY KEY(binding, dataset)
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS ge_svc_ds ON grant_entries(service, dataset)");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS lineage_nodes (
                    service TEXT NOT NULL,
                    node_id TEXT NOT NULL,
                    schema_name TEXT NOT NULL,
                    tbl_name TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    status TEXT,
                    refresh TEXT,
                    sync_flag TEXT,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY(service, node_id)
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS ln_svc_schema ON lineage_nodes(service, schema_name, tbl_name)");
        sql.execute("CREATE INDEX IF NOT EXISTS ln_svc_kind ON lineage_nodes(service, kind)");
        sql.execute(
                """
                CREATE TABLE IF NOT EXISTS lineage_edges (
                    service TEXT NOT NULL,
                    from_id TEXT NOT NULL,
                    to_id TEXT NOT NULL,
                    relation TEXT NOT NULL,
                    PRIMARY KEY(service, from_id, to_id, relation)
                )
                """);
        sql.execute("CREATE INDEX IF NOT EXISTS le_from ON lineage_edges(service, from_id)");
        sql.execute("CREATE INDEX IF NOT EXISTS le_to ON lineage_edges(service, to_id)");
    }

    private void migrateLegacy(LegacyBlob legacy) throws Exception {
        var cat = new SqlCatalog();
        db.setAutoCommit(false);
        try {
            if (legacy.releases != null) {
                for (var r : legacy.releases.values()) cat.putRelease(r);
            }
            if (legacy.grants != null) {
                for (var entry : legacy.grants.entrySet()) {
                    String binding = entry.getKey();
                    int slash = binding.indexOf('/');
                    if (slash > 0) {
                        cat.replaceGrants(binding, binding.substring(slash + 1), entry.getValue());
                    }
                }
            }
            db.commit();
        } catch (Exception e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
    }

    private void persistControlBlob(byte[] encrypted) throws SQLException {
        try (var st = db.prepareStatement("REPLACE INTO state VALUES(1,?)")) {
            st.setBytes(1, encrypted);
            st.executeUpdate();
        }
    }

    private void insertAuditBatch(List<Event> events) throws Exception {
        if (events == null || events.isEmpty()) return;
        try (var audit =
                db.prepareStatement(
                        "INSERT INTO audit VALUES(?,?,?) ON CONFLICT(id) DO NOTHING")) {
            for (var event : events) {
                audit.setString(1, event.id());
                audit.setLong(2, event.time());
                audit.setBytes(3, secrets.seal(JSON.writeValueAsBytes(event)));
                audit.addBatch();
            }
            audit.executeBatch();
        }
    }

    private State copyControlState() {
        try {
            State s = JSON.readValue(cachedControlJson, State.class);
            if (failedWrite) s.alert("STATE_WRITE_FAILED", "local");
            return s;
        } catch (Exception e) {
            throw new IllegalStateException("State unavailable", e);
        }
    }

    @Override
    protected byte[] payload() throws SQLException {
        try (Statement sql = db.createStatement();
                ResultSet rs = sql.executeQuery("SELECT payload FROM state WHERE id=1")) {
            if (!rs.next()) throw new SQLException("Missing state");
            return rs.getBytes(1);
        }
    }

    @Override
    protected void persist(byte[] encrypted, List<Event> events) throws Exception {
        db.setAutoCommit(false);
        try {
            persistControlBlob(encrypted);
            insertAuditBatch(events);
            db.commit();
        } catch (Exception e) {
            try {
                db.rollback();
            } catch (SQLException rollback) {
                e.addSuppressed(rollback);
                close();
            }
            throw e;
        } finally {
            if (!db.isClosed()) db.setAutoCommit(true);
        }
    }

    @Override
    public synchronized <T> T read(Function<State, T> action) {
        return action.apply(copyControlState());
    }

    @Override
    public synchronized <T> T write(Function<State, T> action) {
        return writeCatalog((s, cat) -> action.apply(s));
    }

    @Override
    public synchronized <T> T readCatalog(BiFunction<State, CatalogRead, T> action) {
        return action.apply(copyControlState(), new SqlCatalog());
    }

    @Override
    public synchronized <T> T writeCatalog(BiFunction<State, CatalogWrite, T> action) {
        State draft = copyControlState();
        try {
            db.setAutoCommit(false);
            digests.clear();
            T result = action.apply(draft, new SqlCatalog());
            var events = draft.events;
            draft.events = new ArrayList<>();
            byte[] nextJson = JSON.writeValueAsBytes(draft);
            if (!Arrays.equals(nextJson, cachedControlJson)) {
                persistControlBlob(secrets.seal(nextJson));
            }
            insertAuditBatch(events);
            db.commit();
            digests.clear();
            cachedControlJson = nextJson;
            failedWrite = false;
            return result;
        } catch (RuntimeException e) {
            rollbackQuietly(e);
            if (!(e instanceof cc.provid.mcp.platform.Problem)) {
                failedWrite = true;
                throw e;
            }
            throw e;
        } catch (Exception e) {
            rollbackQuietly(e);
            failedWrite = true;
            throw new IllegalStateException("Cannot commit state", e);
        } finally {
            try {
                if (!db.isClosed()) db.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
        }
    }

    private void rollbackQuietly(Exception e) {
        digests.clear();
        try {
            if (!db.isClosed()) db.rollback();
        } catch (SQLException rollback) {
            e.addSuppressed(rollback);
        }
    }

    @Override
    public synchronized void recordAudit(Event event) {
        if (ALERT_OUTCOMES.contains(event.outcome())) {
            write(
                    s -> {
                        s.event(event);
                        return null;
                    });
            return;
        }
        try {
            insertAuditBatch(List.of(event));
            failedWrite = false;
        } catch (Exception e) {
            failedWrite = true;
            throw new IllegalStateException("Cannot commit audit", e);
        }
    }

    @Override
    protected List<Event> history(int limit) throws Exception {
        try (var sql =
                db.prepareStatement(
                        "SELECT payload FROM audit ORDER BY stamp DESC,id DESC LIMIT ?")) {
            sql.setInt(1, limit);
            var rows = new ArrayList<Event>();
            try (var rs = sql.executeQuery()) {
                while (rs.next())
                    rows.add(JSON.readValue(secrets.open(rs.getBytes(1)), Event.class));
            }
            return rows;
        }
    }

    @Override
    public synchronized void prune(long before) {
        try (var sql = db.prepareStatement("DELETE FROM audit WHERE stamp<?")) {
            sql.setLong(1, before);
            sql.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Audit cleanup failed", e);
        }
    }

    /** Replaces entire catalog/grants in one shot during snapshot restore (`Transfer.import-state`). */
    synchronized void replaceSnapshot(
            State control, List<Release> releases, Map<String, List<String>> grants, List<Event> events)
            throws Exception {
        db.setAutoCommit(false);
        try (Statement st = db.createStatement()) {
            st.execute("DELETE FROM releases");
            st.execute("DELETE FROM release_upstreams");
            st.execute("DELETE FROM release_metrics");
            st.execute("DELETE FROM catalog_fts");
            st.execute("DELETE FROM grant_entries");
            st.execute("DELETE FROM audit");
            var cat = new SqlCatalog();
            if (releases != null) {
                for (var r : releases) cat.putRelease(r);
            }
            if (grants != null) {
                for (var e : grants.entrySet()) {
                    String binding = e.getKey();
                    int slash = binding.indexOf('/');
                    if (slash > 0) cat.replaceGrants(binding, binding.substring(slash + 1), e.getValue());
                }
            }
            control.events = new ArrayList<>();
            byte[] json = JSON.writeValueAsBytes(control);
            persistControlBlob(secrets.seal(json));
            insertAuditBatch(events);
            db.commit();
            digests.clear();
            cachedControlJson = json;
        } catch (Exception e) {
            rollbackQuietly(e);
            throw e;
        } finally {
            if (!db.isClosed()) db.setAutoCommit(true);
        }
    }

    @Override
    public synchronized void close() {
        try {
            db.close();
        } catch (SQLException e) {
            throw new IllegalStateException("State close failed", e);
        }
    }

    private final class SqlCatalog implements CatalogWrite {
        @Override
        public Optional<Release> getRelease(String service, String dataset) {
            try (var st = db.prepareStatement("SELECT payload FROM releases WHERE key=?")) {
                st.setString(1, service + "/" + dataset);
                try (var rs = st.executeQuery()) {
                    if (!rs.next()) return Optional.empty();
                    return Optional.of(JSON.readValue(rs.getBytes(1), Release.class));
                }
            } catch (Exception e) {
                throw new IllegalStateException("Catalog read failed", e);
            }
        }

        @Override
        public List<Release> getReleases(String service, Collection<String> datasets) {
            if (datasets == null || datasets.isEmpty()) return List.of();
            var list = List.copyOf(datasets);
            var out = new ArrayList<Release>(list.size());
            // Chunk IN clauses cleanly under SQLite 999-parameter limit
            for (int i = 0; i < list.size(); i += 500) {
                var chunk = list.subList(i, Math.min(i + 500, list.size()));
                String marks = String.join(",", Collections.nCopies(chunk.size(), "?"));
                try (var st =
                        db.prepareStatement(
                                "SELECT payload FROM releases WHERE service=? AND dataset IN ("
                                        + marks
                                        + ")")) {
                    st.setString(1, service);
                    for (int j = 0; j < chunk.size(); j++) st.setString(j + 2, chunk.get(j));
                    try (var rs = st.executeQuery()) {
                        while (rs.next()) out.add(JSON.readValue(rs.getBytes(1), Release.class));
                    }
                } catch (Exception e) {
                    throw new IllegalStateException("Catalog batch read failed", e);
                }
            }
            return out;
        }

        @Override
        public Set<String> existingDatasets(String service, Collection<String> datasets) {
            if (datasets == null || datasets.isEmpty()) return Set.of();
            var list = List.copyOf(datasets);
            var out = new HashSet<String>();
            for (int i = 0; i < list.size(); i += 500) {
                var chunk = list.subList(i, Math.min(i + 500, list.size()));
                String marks = String.join(",", Collections.nCopies(chunk.size(), "?"));
                try (var st =
                        db.prepareStatement(
                                "SELECT dataset FROM releases WHERE service=? AND dataset IN ("
                                        + marks
                                        + ")")) {
                    st.setString(1, service);
                    for (int j = 0; j < chunk.size(); j++) st.setString(j + 2, chunk.get(j));
                    try (var rs = st.executeQuery()) {
                        while (rs.next()) out.add(rs.getString(1));
                    }
                } catch (SQLException e) {
                    throw new IllegalStateException("Catalog existence check failed", e);
                }
            }
            return out;
        }

        @Override
        public Page<ReleaseSummary> listReleases(
                String service, String namespace, String q, Boolean published, int page, int pageSize) {
            int ps = Math.max(1, Math.min(200, pageSize));
            int p = Math.max(1, page);
            int offset = (p - 1) * ps;

            var where = new StringBuilder("WHERE 1=1");
            var params = new ArrayList<Object>();
            if (service != null && !service.isBlank()) {
                where.append(" AND r.service = ?");
                params.add(service);
            }
            if (namespace != null && !namespace.isBlank()) {
                where.append(" AND r.namespace = ?");
                params.add(namespace);
            }
            if (published != null) {
                where.append(" AND r.published = ?");
                params.add(published ? 1 : 0);
            }
            appendSearchPredicate(where, params, "r", q);

            long total = queryCount("SELECT count(*) FROM releases r " + where, params);
            var items = new ArrayList<ReleaseSummary>(ps);
            String sql =
                    "SELECT r.payload FROM releases r "
                            + where
                            + " ORDER BY r.service, r.dataset LIMIT ? OFFSET ?";
            try (var st = db.prepareStatement(sql)) {
                int idx = bindParams(st, params, 1);
                st.setInt(idx++, ps);
                st.setInt(idx, offset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) {
                        Release r = JSON.readValue(rs.getBytes(1), Release.class);
                        items.add(
                                new ReleaseSummary(
                                        r.service(),
                                        r.dataset(),
                                        r.namespace(),
                                        r.table(),
                                        r.scopeColumn(),
                                        r.columns().size(),
                                        r.metrics().size(),
                                        r.version(),
                                        r.published(),
                                        r.primaryKey(),
                                        r.dataVersion(),
                                        r.upstreams()));
                    }
                }
            } catch (Exception e) {
                throw new IllegalStateException("Release pagination failed", e);
            }
            return new Page<>(items, total, p, ps);
        }

        @Override
        public Page<MetricEntry> listMetrics(
                String service, String dataset, String q, int page, int pageSize) {
            int ps = Math.max(1, Math.min(200, pageSize));
            int p = Math.max(1, page);
            int offset = (p - 1) * ps;

            var where = new StringBuilder("WHERE 1=1");
            var params = new ArrayList<Object>();
            if (service != null && !service.isBlank()) {
                where.append(" AND m.service = ?");
                params.add(service);
            }
            if (dataset != null && !dataset.isBlank()) {
                where.append(" AND m.dataset = ?");
                params.add(dataset);
            }
            if (q != null && !q.isBlank()) {
                for (String term : q.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
                    if (term.isEmpty()) continue;
                    where.append(" AND m.search_text LIKE ? ESCAPE '\\'");
                    params.add("%" + escapeLike(term) + "%");
                }
            }

            long total = queryCount("SELECT count(*) FROM release_metrics m " + where, params);
            var items = new ArrayList<MetricEntry>(ps);
            String sql =
                    """
                    SELECT m.service, m.dataset, m.metric_id, m.name, m.func, m.field,
                           m.denominator, m.unit, m.date_field, m.grain, m.complete_through,
                           m.denominator_through, m.description, m.time_zone, m.currency
                    FROM release_metrics m
                    """
                            + where
                            + " ORDER BY m.service, m.dataset, m.metric_id LIMIT ? OFFSET ?";
            try (var st = db.prepareStatement(sql)) {
                int idx = bindParams(st, params, 1);
                st.setInt(idx++, ps);
                st.setInt(idx, offset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) {
                        items.add(
                                new MetricEntry(
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getString(5),
                                        rs.getString(6),
                                        rs.getString(7),
                                        rs.getString(8),
                                        rs.getString(9),
                                        rs.getString(10),
                                        rs.getString(11),
                                        rs.getString(12),
                                        rs.getString(13),
                                        rs.getString(14),
                                        rs.getString(15)));
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Metric pagination failed", e);
            }
            return new Page<>(items, total, p, ps);
        }

        @Override
        public List<String> listReleaseNamespaces(String service) {
            var out = new ArrayList<String>();
            boolean filtered = service != null && !service.isBlank();
            String sql =
                    "SELECT DISTINCT namespace FROM releases"
                            + (filtered ? " WHERE service = ?" : "")
                            + " ORDER BY namespace LIMIT 500";
            try (var st = db.prepareStatement(sql)) {
                if (filtered) st.setString(1, service);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) out.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Namespace query failed", e);
            }
            return out;
        }

        @Override
        public Map<String, Object> catalogStats() {
            var stats = new LinkedHashMap<String, Object>();
            try (var st = db.createStatement()) {
                try (var rs =
                        st.executeQuery(
                                "SELECT count(*), COALESCE(SUM(published),0), COALESCE(SUM(metric_count),0) FROM releases")) {
                    if (rs.next()) {
                        stats.put("releases", rs.getLong(1));
                        stats.put("published", rs.getLong(2));
                        stats.put("metrics", rs.getLong(3));
                    }
                }
                var lineageBySvc = new LinkedHashMap<String, Object>();
                try (var rs =
                        st.executeQuery(
                                "SELECT service, count(*), MAX(updated_at) FROM lineage_nodes GROUP BY service")) {
                    while (rs.next()) {
                        lineageBySvc.put(
                                rs.getString(1),
                                Map.of("nodes", rs.getLong(2), "updatedAt", rs.getLong(3)));
                    }
                }
                stats.put("lineage", lineageBySvc);
            } catch (SQLException e) {
                throw new IllegalStateException("Catalog stats failed", e);
            }
            return stats;
        }

        @Override
        public List<String> getGrants(String binding) {
            var out = new ArrayList<String>();
            try (var st =
                    db.prepareStatement(
                            "SELECT dataset FROM grant_entries WHERE binding=? ORDER BY dataset")) {
                st.setString(1, binding);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) out.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Grant lookup failed", e);
            }
            return out;
        }

        @Override
        public int countGrants(String binding) {
            return (int)
                    queryCount(
                            "SELECT count(*) FROM grant_entries WHERE binding=?",
                            List.of(binding));
        }

        @Override
        public boolean hasGrant(String binding, String dataset) {
            return queryCount(
                            "SELECT count(*) FROM grant_entries WHERE binding=? AND dataset=?",
                            List.of(binding, dataset))
                    > 0;
        }

        @Override
        public List<String> listGrantBindingsForDataset(String service, String dataset) {
            var out = new ArrayList<String>();
            try (var st =
                    db.prepareStatement(
                            "SELECT binding FROM grant_entries WHERE service=? AND dataset=?")) {
                st.setString(1, service);
                st.setString(2, dataset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) out.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Grant bindings query failed", e);
            }
            return out;
        }

        @Override
        public List<String> listGrantedDatabases(String binding, String service) {
            var out = new ArrayList<String>();
            try (var st =
                    db.prepareStatement(
                            """
                            SELECT DISTINCT r.namespace
                            FROM grant_entries g
                            JOIN releases r ON r.key = (g.service || '/' || g.dataset)
                            WHERE g.binding = ? AND r.service = ? AND r.published = 1
                            ORDER BY r.namespace
                            """)) {
                st.setString(1, binding);
                st.setString(2, service);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) out.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Granted databases failed", e);
            }
            return out;
        }

        @Override
        public Page<String> listGrantedTables(
                String binding, String service, String namespace, String prefix, int page, int pageSize) {
            int ps = Math.max(1, Math.min(200, pageSize));
            int p = Math.max(1, page);
            int offset = (p - 1) * ps;

            var where =
                    new StringBuilder(
                            "FROM grant_entries g JOIN releases r ON r.key = (g.service || '/' ||"
                                    + " g.dataset) WHERE g.binding=? AND r.service=? AND"
                                    + " r.published=1 AND r.namespace=?");
            var params = new ArrayList<Object>(List.of(binding, service, namespace));
            if (prefix != null && !prefix.isBlank()) {
                where.append(" AND LOWER(r.tbl) LIKE ? ESCAPE '\\'");
                params.add(escapeLike(prefix.trim().toLowerCase(Locale.ROOT)) + "%");
            }
            long total = queryCount("SELECT count(*) " + where, params);
            var items = new ArrayList<String>(ps);
            try (var st =
                    db.prepareStatement("SELECT r.tbl " + where + " ORDER BY r.tbl LIMIT ? OFFSET ?")) {
                int idx = bindParams(st, params, 1);
                st.setInt(idx++, ps);
                st.setInt(idx, offset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) items.add(rs.getString(1));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Granted tables failed", e);
            }
            return new Page<>(items, total, p, ps);
        }

        @Override
        public Page<Release> searchGrantedCatalog(
                String binding, String service, String query, int page, int pageSize) {
            int ps = Math.max(1, Math.min(100, pageSize));
            int p = Math.max(1, page);
            int offset = (p - 1) * ps;

            var where =
                    new StringBuilder(
                            "FROM grant_entries g JOIN releases r ON r.key = (g.service || '/' ||"
                                    + " g.dataset) WHERE g.binding=? AND r.service=? AND"
                                    + " r.published=1");
            var params = new ArrayList<Object>(List.of(binding, service));
            appendSearchPredicate(where, params, "r", query);

            long total = queryCount("SELECT count(*) " + where, params);
            var items = new ArrayList<Release>(ps);
            try (var st =
                    db.prepareStatement(
                            "SELECT r.payload " + where + " ORDER BY r.dataset LIMIT ? OFFSET ?")) {
                int idx = bindParams(st, params, 1);
                st.setInt(idx++, ps);
                st.setInt(idx, offset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) items.add(JSON.readValue(rs.getBytes(1), Release.class));
                }
            } catch (Exception e) {
                throw new IllegalStateException("Granted catalog search failed", e);
            }
            return new Page<>(items, total, p, ps);
        }

        @Override
        public String grantsDigest(String binding, String service) {
            if (digests.size() >= 4096) digests.clear();
            return digests.computeIfAbsent(binding + "/" + service, k -> computeDigest(binding, service));
        }

        private String computeDigest(String binding, String service) {
            var parts = new ArrayList<String>();
            try (var st =
                    db.prepareStatement(
                            """
                            SELECT r.dataset, r.version
                            FROM grant_entries g
                            JOIN releases r ON r.key = (g.service || '/' || g.dataset)
                            WHERE g.binding = ? AND r.service = ? AND r.published = 1
                            ORDER BY r.dataset
                            """)) {
                st.setString(1, binding);
                st.setString(2, service);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) parts.add(rs.getString(1) + ":" + rs.getLong(2));
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Catalog digest failed", e);
            }
            return Secrets.digest(String.join("|", parts));
        }

        @Override
        public List<Release> listAllReleases() {
            var out = new ArrayList<Release>();
            try (var st = db.createStatement();
                    var rs = st.executeQuery("SELECT payload FROM releases ORDER BY key")) {
                while (rs.next()) out.add(JSON.readValue(rs.getBytes(1), Release.class));
            } catch (Exception e) {
                throw new IllegalStateException("Release export failed", e);
            }
            return out;
        }

        @Override
        public Map<String, List<String>> listAllGrants() {
            var out = new TreeMap<String, List<String>>();
            try (var st = db.createStatement();
                    var rs =
                            st.executeQuery(
                                    "SELECT binding, dataset FROM grant_entries ORDER BY binding, dataset")) {
                while (rs.next())
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
                            .add(rs.getString(2));
            } catch (SQLException e) {
                throw new IllegalStateException("Grant export failed", e);
            }
            return out;
        }

        @Override
        public void putRelease(Release r) {
            String key = r.service() + "/" + r.dataset();
            var metricIds =
                    r.metrics().stream().map(m -> Objects.toString(m.id(), "")).collect(Collectors.joining(" "));
            var metricNames =
                    r.metrics().stream().map(m -> Objects.toString(m.name(), "")).collect(Collectors.joining(" "));
            var colsText = String.join(" ", r.columns());
            String searchBody =
                    (r.dataset() + " " + metricIds + " " + metricNames + " " + colsText)
                            .toLowerCase(Locale.ROOT);
            try {
                try (var st =
                        db.prepareStatement(
                                """
                                REPLACE INTO releases
                                (key, service, dataset, namespace, tbl, scope_column, published,
                                 version, metric_count, primary_key, data_version, search_text, payload)
                                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                                """)) {
                    st.setString(1, key);
                    st.setString(2, r.service());
                    st.setString(3, r.dataset());
                    st.setString(4, r.namespace());
                    st.setString(5, r.table());
                    st.setString(6, r.scopeColumn());
                    st.setInt(7, r.published() ? 1 : 0);
                    st.setLong(8, r.version());
                    st.setInt(9, r.metrics().size());
                    st.setString(10, r.primaryKey());
                    st.setString(11, r.dataVersion());
                    st.setString(12, searchBody);
                    st.setBytes(13, JSON.writeValueAsBytes(r));
                    st.executeUpdate();
                }
                try (var delUp =
                        db.prepareStatement(
                                "DELETE FROM release_upstreams WHERE service=? AND to_dataset=?")) {
                    delUp.setString(1, r.service());
                    delUp.setString(2, r.dataset());
                    delUp.executeUpdate();
                }
                if (!r.upstreams().isEmpty()) {
                    try (var insUp =
                            db.prepareStatement(
                                    "INSERT OR IGNORE INTO release_upstreams(service, from_dataset, to_dataset) VALUES(?,?,?)")) {
                        for (String up : r.upstreams()) {
                            insUp.setString(1, r.service());
                            insUp.setString(2, up);
                            insUp.setString(3, r.dataset());
                            insUp.addBatch();
                        }
                        insUp.executeBatch();
                    }
                }
                try (var delM =
                        db.prepareStatement(
                                "DELETE FROM release_metrics WHERE service=? AND dataset=?")) {
                    delM.setString(1, r.service());
                    delM.setString(2, r.dataset());
                    delM.executeUpdate();
                }
                try (var insM =
                        db.prepareStatement(
                                """
                                REPLACE INTO release_metrics
                                (service, dataset, metric_id, name, func, field, denominator, unit,
                                 date_field, grain, complete_through, denominator_through,
                                 description, time_zone, currency, search_text)
                                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                """)) {
                    for (var m : r.metrics()) {
                        String ms =
                                (r.dataset()
                                                + " "
                                                + m.id()
                                                + " "
                                                + Objects.toString(m.name(), "")
                                                + " "
                                                + m.field()
                                                + " "
                                                + Objects.toString(m.description(), ""))
                                        .toLowerCase(Locale.ROOT);
                        insM.setString(1, r.service());
                        insM.setString(2, r.dataset());
                        insM.setString(3, m.id());
                        insM.setString(4, m.name());
                        insM.setString(5, m.function());
                        insM.setString(6, m.field());
                        insM.setString(7, m.denominator());
                        insM.setString(8, m.unit());
                        insM.setString(9, m.dateField());
                        insM.setString(10, m.grain());
                        insM.setString(11, m.completeThrough());
                        insM.setString(12, m.denominatorThrough());
                        insM.setString(13, m.description());
                        insM.setString(14, m.timeZone());
                        insM.setString(15, m.currency());
                        insM.setString(16, ms);
                        insM.addBatch();
                    }
                    insM.executeBatch();
                }
                try (var delFts = db.prepareStatement("DELETE FROM catalog_fts WHERE key=?")) {
                    delFts.setString(1, key);
                    delFts.executeUpdate();
                }
                try (var insFts =
                        db.prepareStatement(
                                "INSERT INTO catalog_fts(key, service, body) VALUES(?,?,?)")) {
                    insFts.setString(1, key);
                    insFts.setString(2, r.service());
                    insFts.setString(3, searchBody);
                    insFts.executeUpdate();
                }
            } catch (Exception e) {
                throw new IllegalStateException("Catalog write failed", e);
            }
        }

        @Override
        public void replaceGrants(String binding, String service, List<String> datasets) {
            removeGrantsForBinding(binding);
            if (datasets == null || datasets.isEmpty()) return;
            try (var st =
                    db.prepareStatement(
                            "INSERT OR IGNORE INTO grant_entries(binding, service, dataset) VALUES(?,?,?)")) {
                for (String ds : datasets) {
                    st.setString(1, binding);
                    st.setString(2, service);
                    st.setString(3, ds);
                    st.addBatch();
                }
                st.executeBatch();
            } catch (SQLException e) {
                throw new IllegalStateException("Grant write failed", e);
            }
        }

        @Override
        public void removeDatasetFromGrants(String service, String dataset) {
            try (var st =
                    db.prepareStatement(
                            "DELETE FROM grant_entries WHERE service=? AND dataset=?")) {
                st.setString(1, service);
                st.setString(2, dataset);
                st.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("Grant revoke failed", e);
            }
        }

        @Override
        public void removeGrantsForBinding(String binding) {
            try (var st = db.prepareStatement("DELETE FROM grant_entries WHERE binding=?")) {
                st.setString(1, binding);
                st.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("Grant removal failed", e);
            }
        }

        @Override
        public void removeGrantsByUser(String user) {
            try (var st = db.prepareStatement("DELETE FROM grant_entries WHERE binding LIKE ? ESCAPE '\\'")) {
                st.setString(1, escapeLike(user) + "/%");
                st.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("User grant cleanup failed", e);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public void saveLineage(String service, Map<String, Object> report) {
            long now = System.currentTimeMillis();
            var nodes = (List<Map<String, Object>>) report.getOrDefault("nodes", List.of());
            var edges = (List<Map<String, Object>>) report.getOrDefault("edges", List.of());
            try {
                try (var delN = db.prepareStatement("DELETE FROM lineage_nodes WHERE service=?")) {
                    delN.setString(1, service);
                    delN.executeUpdate();
                }
                try (var delE = db.prepareStatement("DELETE FROM lineage_edges WHERE service=?")) {
                    delE.setString(1, service);
                    delE.executeUpdate();
                }
                try (var insN =
                        db.prepareStatement(
                                """
                                REPLACE INTO lineage_nodes
                                (service, node_id, schema_name, tbl_name, kind, status, refresh, sync_flag, updated_at)
                                VALUES (?,?,?,?,?,?,?,?,?)
                                """)) {
                    for (var n : nodes) {
                        insN.setString(1, service);
                        insN.setString(2, Objects.toString(n.get("id"), ""));
                        insN.setString(3, Objects.toString(n.get("schema"), ""));
                        insN.setString(4, Objects.toString(n.get("table"), ""));
                        insN.setString(5, Objects.toString(n.get("kind"), "BASE_TABLE"));
                        insN.setString(6, n.get("status") == null ? null : n.get("status").toString());
                        insN.setString(7, n.get("refresh") == null ? null : n.get("refresh").toString());
                        insN.setString(8, n.get("sync") == null ? null : n.get("sync").toString());
                        insN.setLong(9, now);
                        insN.addBatch();
                    }
                    insN.executeBatch();
                }
                try (var insE =
                        db.prepareStatement(
                                "INSERT OR IGNORE INTO lineage_edges(service, from_id, to_id, relation) VALUES(?,?,?,?)")) {
                    for (var e : edges) {
                        insE.setString(1, service);
                        insE.setString(2, Objects.toString(e.get("from"), ""));
                        insE.setString(3, Objects.toString(e.get("to"), ""));
                        insE.setString(4, Objects.toString(e.get("relation"), "VIEW_SOURCE"));
                        insE.addBatch();
                    }
                    insE.executeBatch();
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Lineage save failed", e);
            }
        }

        @Override
        public Map<String, Object> lineageSummary(String service) {
            try {
                long nodes =
                        queryCount(
                                "SELECT count(*) FROM lineage_nodes WHERE service=?",
                                List.of(service));
                long edges =
                        queryCount(
                                "SELECT count(*) FROM lineage_edges WHERE service=?",
                                List.of(service));
                var byKind = new LinkedHashMap<String, Long>();
                long updatedAt = 0;
                try (var st =
                        db.prepareStatement(
                                "SELECT kind, count(*), MAX(updated_at) FROM lineage_nodes WHERE service=? GROUP BY kind")) {
                    st.setString(1, service);
                    try (var rs = st.executeQuery()) {
                        while (rs.next()) {
                            byKind.put(rs.getString(1), rs.getLong(2));
                            updatedAt = Math.max(updatedAt, rs.getLong(3));
                        }
                    }
                }
                var schemas = new ArrayList<String>();
                try (var st =
                        db.prepareStatement(
                                "SELECT DISTINCT schema_name FROM lineage_nodes WHERE service=? ORDER BY schema_name LIMIT 500")) {
                    st.setString(1, service);
                    try (var rs = st.executeQuery()) {
                        while (rs.next()) schemas.add(rs.getString(1));
                    }
                }
                return Map.of(
                        "service", service,
                        "nodes", nodes,
                        "edges", edges,
                        "byKind", byKind,
                        "schemas", schemas,
                        "updatedAt", updatedAt);
            } catch (SQLException e) {
                throw new IllegalStateException("Lineage summary failed", e);
            }
        }

        @Override
        public Page<Map<String, Object>> searchLineageNodes(
                String service, String schema, String kind, String q, int page, int pageSize) {
            int ps = Math.max(1, Math.min(200, pageSize));
            int p = Math.max(1, page);
            int offset = (p - 1) * ps;

            var where = new StringBuilder("WHERE n.service = ?");
            var params = new ArrayList<Object>(List.of(service));
            if (schema != null && !schema.isBlank()) {
                where.append(" AND n.schema_name = ?");
                params.add(schema);
            }
            if (kind != null && !kind.isBlank()) {
                where.append(" AND n.kind = ?");
                params.add(kind);
            }
            if (q != null && !q.isBlank()) {
                where.append(" AND LOWER(n.node_id) LIKE ? ESCAPE '\\'");
                params.add("%" + escapeLike(q.trim().toLowerCase(Locale.ROOT)) + "%");
            }

            long total = queryCount("SELECT count(*) FROM lineage_nodes n " + where, params);
            var items = new ArrayList<Map<String, Object>>(ps);
            String sql =
                    """
                    SELECT n.node_id, n.schema_name, n.tbl_name, n.kind, n.status, n.refresh, n.sync_flag,
                           (SELECT count(*) FROM lineage_edges e WHERE e.service=n.service AND e.to_id=n.node_id) AS up_cnt,
                           (SELECT count(*) FROM lineage_edges e WHERE e.service=n.service AND e.from_id=n.node_id) AS dn_cnt
                    FROM lineage_nodes n
                    """
                            + where
                            + " ORDER BY (up_cnt + dn_cnt) DESC, n.node_id LIMIT ? OFFSET ?";
            try (var st = db.prepareStatement(sql)) {
                int idx = bindParams(st, params, 1);
                st.setInt(idx++, ps);
                st.setInt(idx, offset);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) {
                        var item = new LinkedHashMap<String, Object>();
                        item.put("id", rs.getString(1));
                        item.put("schema", rs.getString(2));
                        item.put("table", rs.getString(3));
                        item.put("kind", rs.getString(4));
                        if (rs.getString(5) != null) item.put("status", rs.getString(5));
                        if (rs.getString(6) != null) item.put("refresh", rs.getString(6));
                        if (rs.getString(7) != null) item.put("sync", rs.getString(7));
                        item.put("upCount", rs.getInt(8));
                        item.put("downCount", rs.getInt(9));
                        items.add(item);
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Lineage search failed", e);
            }
            return new Page<>(items, total, p, ps);
        }

        @Override
        public Map<String, Object> queryLineageSubgraph(
                String service, String anchor, int upDepth, int downDepth, boolean includeFk, int maxNodes) {
            String fkFilter = includeFk ? "" : " AND relation <> 'FK_REF'";
            return bfsSubgraph(
                    service,
                    anchor,
                    upDepth,
                    downDepth,
                    maxNodes,
                    nodeId -> fetchNeighbors("SELECT from_id, relation FROM lineage_edges WHERE service=? AND to_id=?" + fkFilter, service, nodeId),
                    nodeId -> fetchNeighbors("SELECT to_id, relation FROM lineage_edges WHERE service=? AND from_id=?" + fkFilter, service, nodeId),
                    ids -> loadLineageNodes(service, ids));
        }

        @Override
        public Map<String, Object> queryReleaseSubgraph(
                String service, String anchor, int upDepth, int downDepth, int maxNodes) {
            return bfsSubgraph(
                    service,
                    anchor,
                    upDepth,
                    downDepth,
                    maxNodes,
                    nodeId -> fetchNeighbors("SELECT from_dataset, 'RELEASE' FROM release_upstreams WHERE service=? AND to_dataset=?", service, nodeId),
                    nodeId -> fetchNeighbors("SELECT to_dataset, 'RELEASE' FROM release_upstreams WHERE service=? AND from_dataset=?", service, nodeId),
                    ids -> loadReleaseNodes(service, ids));
        }

        private record Neighbor(String id, String relation) {}

        @FunctionalInterface
        private interface NeighborFetcher {
            List<Neighbor> fetch(String nodeId) throws SQLException;
        }

        @FunctionalInterface
        private interface NodeLoader {
            Map<String, Map<String, Object>> load(Collection<String> ids) throws Exception;
        }

        private List<Neighbor> fetchNeighbors(String sql, String service, String nodeId)
                throws SQLException {
            var out = new ArrayList<Neighbor>();
            try (var st = db.prepareStatement(sql)) {
                st.setString(1, service);
                st.setString(2, nodeId);
                try (var rs = st.executeQuery()) {
                    while (rs.next()) out.add(new Neighbor(rs.getString(1), rs.getString(2)));
                }
            }
            return out;
        }

        private Map<String, Map<String, Object>> loadLineageNodes(String service, Collection<String> ids)
                throws SQLException {
            var map = new LinkedHashMap<String, Map<String, Object>>();
            var list = List.copyOf(ids);
            for (int i = 0; i < list.size(); i += 500) {
                var chunk = list.subList(i, Math.min(i + 500, list.size()));
                String marks = String.join(",", Collections.nCopies(chunk.size(), "?"));
                try (var st =
                        db.prepareStatement(
                                "SELECT node_id, schema_name, tbl_name, kind, status, refresh, sync_flag FROM lineage_nodes WHERE service=? AND node_id IN ("
                                        + marks
                                        + ")")) {
                    st.setString(1, service);
                    for (int j = 0; j < chunk.size(); j++) st.setString(j + 2, chunk.get(j));
                    try (var rs = st.executeQuery()) {
                        while (rs.next()) {
                            var item = new LinkedHashMap<String, Object>();
                            item.put("id", rs.getString(1));
                            item.put("schema", rs.getString(2));
                            item.put("table", rs.getString(3));
                            item.put("kind", rs.getString(4));
                            if (rs.getString(5) != null) item.put("status", rs.getString(5));
                            if (rs.getString(6) != null) item.put("refresh", rs.getString(6));
                            if (rs.getString(7) != null) item.put("sync", rs.getString(7));
                            map.put(rs.getString(1), item);
                        }
                    }
                }
            }
            return map;
        }

        private Map<String, Map<String, Object>> loadReleaseNodes(String service, Collection<String> ids)
                throws Exception {
            var map = new LinkedHashMap<String, Map<String, Object>>();
            for (Release r : getReleases(service, ids)) {
                var item = new LinkedHashMap<String, Object>();
                item.put("id", r.dataset());
                item.put("schema", r.namespace());
                item.put("table", r.table());
                item.put("kind", "RELEASE");
                item.put("status", r.published() ? "v" + r.version() : "PAUSED");
                item.put("published", r.published());
                item.put("columnCount", r.columns().size());
                item.put("metricCount", r.metrics().size());
                if (r.scopeColumn() != null) item.put("scopeColumn", r.scopeColumn());
                map.put(r.dataset(), item);
            }
            return map;
        }

        private Map<String, Object> bfsSubgraph(
                String service,
                String anchor,
                int upDepth,
                int downDepth,
                int maxNodes,
                NeighborFetcher upFetcher,
                NeighborFetcher downFetcher,
                NodeLoader nodeLoader) {
            int maxUp = Math.max(0, Math.min(4, upDepth));
            int maxDown = Math.max(0, Math.min(4, downDepth));
            int cap = Math.max(10, Math.min(300, maxNodes));
            var visited = new LinkedHashSet<String>();
            var edgeKeys = new LinkedHashSet<List<String>>();
            boolean truncated = false;

            if (anchor == null || anchor.isBlank()) {
                return Map.of(
                        "service", service,
                        "anchor", "",
                        "nodes", List.of(),
                        "edges", List.of(),
                        "truncated", false);
            }
            visited.add(anchor);
            try {
                truncated = bfsDirection(anchor, maxUp, cap, visited, edgeKeys, true, upFetcher);
                truncated |= bfsDirection(anchor, maxDown, cap, visited, edgeKeys, false, downFetcher);
                var loaded = nodeLoader.load(visited);
                var nodeList = new ArrayList<Map<String, Object>>(visited.size());
                for (String id : visited) {
                    var n = loaded.get(id);
                    if (n == null) {
                        int dot = id.lastIndexOf('.');
                        n = new LinkedHashMap<>();
                        n.put("id", id);
                        n.put("schema", dot > 0 ? id.substring(0, dot) : "");
                        n.put("table", dot > 0 ? id.substring(dot + 1) : id);
                        n.put("kind", "EXTERNAL_TABLE");
                    }
                    nodeList.add(n);
                }
                var edgeList =
                        edgeKeys.stream()
                                .map(
                                        k ->
                                                Map.<String, Object>of(
                                                        "from", k.get(0),
                                                        "to", k.get(1),
                                                        "relation", k.get(2)))
                                .toList();
                return Map.of(
                        "service", service,
                        "anchor", anchor,
                        "upDepth", maxUp,
                        "downDepth", maxDown,
                        "truncated", truncated,
                        "nodes", nodeList,
                        "edges", edgeList);
            } catch (Exception e) {
                throw new IllegalStateException("Subgraph query failed", e);
            }
        }

        private static boolean bfsDirection(
                String start,
                int maxDepth,
                int cap,
                Set<String> visited,
                Set<List<String>> edgeKeys,
                boolean upstream,
                NeighborFetcher fetcher)
                throws SQLException {
            if (maxDepth <= 0) return false;
            var queue = new ArrayDeque<Map.Entry<String, Integer>>();
            var seenDir = new HashSet<String>();
            queue.add(Map.entry(start, 0));
            seenDir.add(start);
            boolean truncated = false;
            while (!queue.isEmpty()) {
                var cur = queue.remove();
                if (cur.getValue() >= maxDepth) continue;
                for (Neighbor nb : fetcher.fetch(cur.getKey())) {
                    if (!visited.contains(nb.id()) && visited.size() >= cap) {
                        truncated = true;
                        continue;
                    }
                    visited.add(nb.id());
                    edgeKeys.add(
                            upstream
                                    ? List.of(nb.id(), cur.getKey(), nb.relation())
                                    : List.of(cur.getKey(), nb.id(), nb.relation()));
                    if (seenDir.add(nb.id())) queue.add(Map.entry(nb.id(), cur.getValue() + 1));
                }
            }
            return truncated;
        }

        private void appendSearchPredicate(
                StringBuilder where, List<Object> params, String alias, String query) {
            if (query == null || query.isBlank()) return;
            var terms =
                    Arrays.stream(query.trim().toLowerCase(Locale.ROOT).split("\\s+"))
                            .filter(s -> !s.isEmpty())
                            .toList();
            if (terms.isEmpty()) return;
            boolean useFts = terms.stream().allMatch(t -> t.length() >= 3);
            if (useFts) {
                String expr =
                        terms.stream()
                                .map(t -> "\"" + t.replace("\"", "\"\"") + "\"")
                                .collect(Collectors.joining(" AND "));
                where.append(
                        " AND "
                                + alias
                                + ".key IN (SELECT key FROM catalog_fts WHERE body MATCH ?)");
                params.add(expr);
            } else {
                for (String term : terms) {
                    where.append(" AND " + alias + ".search_text LIKE ? ESCAPE '\\'");
                    params.add("%" + escapeLike(term) + "%");
                }
            }
        }

        private long queryCount(String sql, List<Object> params) {
            try (var st = db.prepareStatement(sql)) {
                bindParams(st, params, 1);
                try (var rs = st.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Count query failed", e);
            }
        }

        private static int bindParams(PreparedStatement st, List<Object> params, int start)
                throws SQLException {
            int idx = start;
            for (Object p : params) st.setObject(idx++, p);
            return idx;
        }

        private static String escapeLike(String raw) {
            return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        }
    }
}
