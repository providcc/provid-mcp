package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

public interface StateStore extends AutoCloseable {
    ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    record Page<T>(List<T> items, long total, int page, int pageSize) {}

    record ReleaseSummary(
            String service,
            String dataset,
            String namespace,
            String table,
            String scopeColumn,
            int columnCount,
            int metricCount,
            long version,
            boolean published,
            String primaryKey,
            String dataVersion,
            List<String> upstreams) {}

    record MetricEntry(
            String service,
            String dataset,
            String id,
            String name,
            String function,
            String field,
            String denominator,
            String unit,
            String dateField,
            String grain,
            String completeThrough,
            String denominatorThrough,
            String description,
            String timeZone,
            String currency) {}

    interface CatalogRead {
        Optional<Release> getRelease(String service, String dataset);

        List<Release> getReleases(String service, Collection<String> datasets);

        Set<String> existingDatasets(String service, Collection<String> datasets);

        Page<ReleaseSummary> listReleases(
                String service, String namespace, String q, Boolean published, int page, int pageSize);

        Page<MetricEntry> listMetrics(
                String service, String dataset, String q, int page, int pageSize);

        List<String> listReleaseNamespaces(String service);

        Map<String, Object> catalogStats();

        List<String> getGrants(String binding);

        int countGrants(String binding);

        boolean hasGrant(String binding, String dataset);

        List<String> listGrantBindingsForDataset(String service, String dataset);

        List<String> listGrantedDatabases(String binding, String service);

        Page<String> listGrantedTables(
                String binding, String service, String namespace, String prefix, int page, int pageSize);

        Page<Release> searchGrantedCatalog(
                String binding, String service, String query, int page, int pageSize);

        default Page<Release> searchVisible(String binding, Principal p, String query, int page, int size) {
            if (p.scopes().isEmpty() || query == null || query.isBlank())
                return searchGrantedCatalog(binding, p.service(), query, page, size);
            var terms = query.trim().toLowerCase(Locale.ROOT).split("\\s+");
            var items = new ArrayList<Release>();
            long count = 0;
            // FTS is only a candidate index. Never expose its raw hit count.
            for (int i = 1; ; i++) {
                var batch = searchGrantedCatalog(binding, p.service(), query, i, 100);
                for (var raw : batch.items()) {
                    var r = p.visible(raw);
                    String body = (r.dataset() + " " + String.join(" ", r.columns()) + " "
                            + String.join(" ", r.metrics().stream().map(m -> m.id() + " " + m.name()).toList()))
                            .toLowerCase(Locale.ROOT);
                    if (!Arrays.stream(terms).allMatch(body::contains)) continue;
                    if (count++ >= (long)(page - 1) * size && items.size() < size) items.add(raw);
                }
                if ((long)i * 100 >= batch.total()) break;
            }
            return new Page<>(items, count, page, size);
        }

        String grantsDigest(String binding, String service);

        List<Release> listAllReleases();

        Map<String, List<String>> listAllGrants();

        Map<String, Object> queryReleaseSubgraph(
                String service, String anchor, int upDepth, int downDepth, int maxNodes);

        Map<String, Object> lineageSummary(String service);

        Page<Map<String, Object>> searchLineageNodes(
                String service, String schema, String kind, String q, int page, int pageSize);

        Map<String, Object> queryLineageSubgraph(
                String service, String anchor, int upDepth, int downDepth, boolean includeFk, int maxNodes);
    }

    interface CatalogWrite extends CatalogRead {
        void putRelease(Release r);

        void replaceGrants(String binding, String service, List<String> datasets);

        void removeDatasetFromGrants(String service, String dataset);

        void removeGrantsForBinding(String binding);

        void removeGrantsByUser(String user);

        void saveLineage(String service, Map<String, Object> report);
    }

    <T> T read(Function<State, T> action);

    <T> T write(Function<State, T> action);

    <T> T readCatalog(BiFunction<State, CatalogRead, T> action);

    <T> T writeCatalog(BiFunction<State, CatalogWrite, T> action);

    void recordAudit(Event event);

    List<Event> audit(int limit);

    void prune(long before);

    void close();

    record User(String passwordHash, boolean admin, boolean enabled, long version) {}

    record Token(
            String user, String type, boolean sql, long expires, String family, String client) {}

    record Code(
            String user,
            boolean sql,
            long expires,
            String challenge,
            String redirect,
            String client) {}

    record Change(
            String id, String region, String fingerprint, List<String> columns, long version) {}

    record Scope(List<String> columns, List<String> metrics, List<String> dimensions, List<String> filters) {
        public Scope(List<String> columns, List<String> metrics) {
            this(columns, metrics, null, null);
        }

        public Scope restrict(List<String> allowed) {
            return new Scope(allowed, metrics,
                    dimensions == null ? null : dimensions.stream().filter(allowed::contains).toList(),
                    filters == null ? null : filters.stream().filter(allowed::contains).toList());
        }
    }

    record Source(String kind, String host, int port, String database, long version) {}

    record DirectorySource(
            String vendor,
            String organization,
            String app,
            String secret,
            String root,
            long version) {}

    record DirectoryUnit(String id, String name, String parent) {}

    enum DirectoryStatus {
        ACTIVE,
        REVIEW,
        DISABLED
    }

    record DirectoryPerson(
            String id, String name, Set<String> departments, DirectoryStatus status) {}

    record DirectorySnapshot(
            Map<String, DirectoryUnit> units,
            Map<String, DirectoryPerson> people,
            long time,
            long version) {}

    record DirectoryLink(
            String source, String externalId, String user, boolean primary, boolean review) {}

    record Principal(
            String service,
            String login,
            String password,
            String region,
            boolean detail,
            long version,
            Map<String, Scope> scopes,
            boolean compat) {
        public Principal {
            scopes = scopes == null ? Map.of() : Map.copyOf(scopes);
        }

        public Principal(
                String service,
                String login,
                String password,
                String region,
                boolean detail,
                long version) {
            this(service, login, password, region, detail, version, Map.of(), false);
        }

        public Principal(
                String service,
                String login,
                String password,
                String region,
                boolean detail,
                long version,
                Map<String, Scope> scopes) {
            this(service, login, password, region, detail, version, scopes, false);
        }

        public List<String> allowedFields(Release r, boolean sql, boolean group) {
            Scope scope = scopes.get(r.dataset());
            var explicit = scope == null ? null : group ? scope.dimensions() : scope.filters();
            if (explicit != null) return explicit;
            if (detail && sql) return r.columns();
            // A filter on the enforced equality can only reduce this subject's rows.
            if (!group && r.effectiveScopeColumn() != null && !"*".equals(region))
                return List.of(r.effectiveScopeColumn());
            return List.of();
        }

        public void checkRegion(Release r) {
            Problem.allowed(r.effectiveScopeColumn() != null || (compat && "*".equals(region)));
        }

        public Release visible(Release r) {
            checkRegion(r);
            var scope = scopes.get(r.dataset());
            if (scope == null) return r;
            var cols = scope.columns();
            String scopeCol = r.effectiveScopeColumn();
            Problem.require(
                    cols != null
                            && (scopeCol == null || cols.contains(scopeCol))
                            && r.columns().containsAll(cols)
                            && (scope.dimensions() == null || cols.containsAll(scope.dimensions()))
                            && (scope.filters() == null || cols.containsAll(scope.filters()))
                            && cols.stream().distinct().count() == cols.size(),
                    "INVALID_COLUMNS");
            var metrics =
                    r.metrics().stream()
                            .filter(
                                    m ->
                                            scope.metrics() == null
                                                    || scope.metrics().contains(m.id()))
                            .filter(
                                    m ->
                                            cols.contains(m.field())
                                                    && (m.denominator() == null
                                                            || cols.contains(m.denominator()))
                                                    && (m.dateField() == null
                                                            || cols.contains(m.dateField()))
                                                    && cols.containsAll(m.requiredDimensions()))
                            .toList();
            Problem.require(
                    scope.metrics() == null || metrics.size() == scope.metrics().size(),
                    "INVALID_METRIC_SCOPE");
            if (cols.equals(r.columns()) && metrics.equals(r.metrics())) return r;
            var comments = new TreeMap<>(r.comments());
            comments.keySet().retainAll(cols);
            return new Release(
                    r.service(),
                    r.dataset(),
                    r.namespace(),
                    r.table(),
                    cols,
                    null,
                    null,
                    r.version(),
                    r.published(),
                    metrics,
                    r.primaryKey() != null && cols.contains(r.primaryKey()) ? r.primaryKey() : null,
                    r.dataVersion(),
                    r.upstreams(),
                    comments,
                    r.scopeColumn());
        }
    }

    record Release(
            String service,
            String dataset,
            String namespace,
            String table,
            List<String> columns,
            String metric,
            String amount,
            long version,
            boolean published,
            List<Metric> metrics,
            String primaryKey,
            String dataVersion,
            List<String> upstreams,
            Map<String, String> comments,
            String scopeColumn) {
        public Release {
            upstreams = upstreams == null ? List.of() : List.copyOf(upstreams);
            comments = comments == null ? Map.of() : new TreeMap<>(comments);
            if (metrics == null) metrics = List.of(Metric.sum(metric, amount));
        }

        public Release(
                String service,
                String dataset,
                String namespace,
                String table,
                List<String> columns,
                String metric,
                String amount,
                long version,
                boolean published,
                List<Metric> metrics,
                String primaryKey,
                String dataVersion,
                List<String> upstreams,
                Map<String, String> comments) {
            this(
                    service,
                    dataset,
                    namespace,
                    table,
                    columns,
                    metric,
                    amount,
                    version,
                    published,
                    metrics,
                    primaryKey,
                    dataVersion,
                    upstreams,
                    comments,
                    null);
        }

        public String effectiveScopeColumn() {
            if (scopeColumn != null && !scopeColumn.isBlank()) return scopeColumn;
            return columns != null && columns.contains("region") ? "region" : null;
        }

        public Release version(long next) {
            return new Release(
                    service,
                    dataset,
                    namespace,
                    table,
                    columns,
                    metric,
                    amount,
                    next,
                    published,
                    metrics,
                    primaryKey,
                    dataVersion,
                    upstreams,
                    comments,
                    scopeColumn);
        }
    }

    record Alert(
            String id,
            String kind,
            String source,
            long first,
            long last,
            long count,
            boolean handled) {}

    record Event(
            String id,
            long time,
            String user,
            String action,
            String service,
            String principal,
            long policy,
            long release,
            String outcome,
            int rows,
            long elapsedMs,
            String client,
            String dataset,
            String truncation) {}

    // Detached per-operation view. Never hold a transaction across a remote call.
    @JsonIgnoreProperties(ignoreUnknown = true)
    final class State {
        public int format = 1;
        public Map<String, User> users = new TreeMap<>();
        public Map<String, String> subjects = new HashMap<>();
        public Map<String, Token> tokens = new HashMap<>();
        public Map<String, Code> codes = new HashMap<>();
        public Map<String, DirectorySource> directories = new TreeMap<>();
        public Map<String, DirectorySnapshot> snapshots = new TreeMap<>();
        public Map<String, DirectoryLink> links = new TreeMap<>();
        public Map<String, Long> eventSequence = new TreeMap<>();
        public Set<String> syncFailed = new TreeSet<>();
        public Map<String, Change> changes = new TreeMap<>();
        public Map<String, Source> sources = new TreeMap<>();
        public Map<String, Principal> principals = new TreeMap<>();
        public Map<String, String> bindings = new TreeMap<>();
        public Map<String, Alert> alerts = new TreeMap<>();
        public List<Event> events = new ArrayList<>();

        public boolean directoryAvailable(String user, long now) {
            for (var link : links.values())
                if (link.primary() && user.equals(link.user())) {
                    var snapshot = snapshots.get(link.source());
                    if (link.review() || snapshot == null || snapshot.time() + 86400 <= now)
                        return false;
                }
            return true;
        }

        public void bumpUserVersion(String user) {
            users.computeIfPresent(
                    user,
                    (k, u) -> new User(u.passwordHash(), u.admin(), u.enabled(), u.version() + 1));
        }

        public void alert(String kind, String source) {
            long now = System.currentTimeMillis();
            String key = kind + "/" + source;
            var old = alerts.get(key);
            if (old == null || old.handled())
                alerts.put(
                        key,
                        new Alert(UUID.randomUUID().toString(), kind, source, now, now, 1, false));
            else
                alerts.put(
                        key,
                        new Alert(
                                old.id(), kind, source, old.first(), now, old.count() + 1, false));
        }

        public void event(Event e) {
            if (Set.of("QUERY_TIMEOUT", "WAREHOUSE_UNAVAILABLE", "QUEUE_FULL", "RESULT_TOO_LARGE")
                    .contains(e.outcome())) alert(e.outcome(), e.service());
            if (events.stream().noneMatch(old -> old.id().equals(e.id()))) events.add(e);
        }

        public void change(String actor, String action) {
            if (action.startsWith("directory.failed:"))
                alert("DIRECTORY_SYNC_FAILED", action.substring(action.indexOf(':') + 1));
            event(
                    new Event(
                            UUID.randomUUID().toString(),
                            System.currentTimeMillis(),
                            actor,
                            action,
                            "",
                            "",
                            0,
                            0,
                            "OK",
                            0,
                            0,
                            null,
                            null,
                            null));
        }
    }
}
