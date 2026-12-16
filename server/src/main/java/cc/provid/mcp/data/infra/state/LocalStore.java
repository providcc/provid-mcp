package cc.provid.mcp.data.infra.state;

import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.data.core.StateStore;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

// Single-process base store (used by test fault injection and shared snapshot serialization).
public abstract class LocalStore implements StateStore {
    public static final ObjectMapper JSON = StateStore.JSON;
    final Secrets secrets;
    protected boolean failedWrite;

    // In-memory catalog storage for non-SQLite test doubles (e.g. FaultStore).
    private final Map<String, Release> memReleases = new TreeMap<>();
    private final Map<String, List<String>> memGrants = new TreeMap<>();

    protected LocalStore(Secrets secrets) {
        this.secrets = secrets;
    }

    protected abstract byte[] payload() throws Exception;

    protected abstract void persist(byte[] encrypted, List<Event> events) throws Exception;

    protected abstract List<Event> history(int limit) throws Exception;

    protected State load() throws Exception {
        State state = JSON.readValue(secrets.open(payload()), State.class);
        if (state.format != 1) throw new IllegalStateException("Unknown format");
        return state;
    }

    protected void save(State state) throws Exception {
        var events = state.events;
        state.events = new ArrayList<>();
        persist(secrets.seal(JSON.writeValueAsBytes(state)), events);
    }

    @Override
    public synchronized <T> T read(Function<State, T> action) {
        State snapshot;
        try {
            snapshot = load();
        } catch (Exception e) {
            throw new IllegalStateException("State unavailable", e);
        }
        if (failedWrite) snapshot.alert("STATE_WRITE_FAILED", "local");
        return action.apply(snapshot);
    }

    @Override
    public synchronized <T> T write(Function<State, T> action) {
        State snapshot = read(s -> s);
        T result = action.apply(snapshot);
        try {
            save(snapshot);
            failedWrite = false;
        } catch (Exception e) {
            failedWrite = true;
            throw new IllegalStateException("Cannot commit state", e);
        }
        return result;
    }

    @Override
    public synchronized <T> T readCatalog(BiFunction<State, CatalogRead, T> action) {
        return read(s -> action.apply(s, new MemCatalog()));
    }

    @Override
    public synchronized <T> T writeCatalog(BiFunction<State, CatalogWrite, T> action) {
        return write(s -> action.apply(s, new MemCatalog()));
    }

    @Override
    public synchronized void recordAudit(Event event) {
        write(
                s -> {
                    s.event(event);
                    return null;
                });
    }

    @Override
    public synchronized List<Event> audit(int limit) {
        try {
            return history(limit);
        } catch (Exception e) {
            throw new IllegalStateException("Audit unavailable", e);
        }
    }

    private final class MemCatalog implements CatalogWrite {
        @Override
        public Optional<Release> getRelease(String service, String dataset) {
            return Optional.ofNullable(memReleases.get(service + "/" + dataset));
        }

        @Override
        public List<Release> getReleases(String service, Collection<String> datasets) {
            var out = new ArrayList<Release>();
            for (String ds : datasets) {
                var r = memReleases.get(service + "/" + ds);
                if (r != null) out.add(r);
            }
            return out;
        }

        @Override
        public Set<String> existingDatasets(String service, Collection<String> datasets) {
            var out = new HashSet<String>();
            for (String ds : datasets) {
                if (memReleases.containsKey(service + "/" + ds)) out.add(ds);
            }
            return out;
        }

        @Override
        public Page<ReleaseSummary> listReleases(
                String service, String namespace, String q, Boolean published, int page, int pageSize) {
            var all =
                    memReleases.values().stream()
                            .filter(r -> service == null || service.isBlank() || service.equals(r.service()))
                            .filter(r -> namespace == null || namespace.isBlank() || namespace.equals(r.namespace()))
                            .filter(r -> published == null || r.published() == published)
                            .filter(r -> q == null || q.isBlank() || r.dataset().toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)))
                            .map(
                                    r ->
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
                                                    r.upstreams()))
                            .toList();
            return paginate(all, page, pageSize);
        }

        @Override
        public Page<MetricEntry> listMetrics(String service, String dataset, String q, int page, int pageSize) {
            var list = new ArrayList<MetricEntry>();
            for (var r : memReleases.values()) {
                if (service != null && !service.isBlank() && !service.equals(r.service())) continue;
                if (dataset != null && !dataset.isBlank() && !dataset.equals(r.dataset())) continue;
                for (var m : r.metrics()) {
                    if (q == null || q.isBlank() || (m.id() + " " + m.name() + " " + r.dataset()).toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT))) {
                        list.add(
                                new MetricEntry(
                                        r.service(),
                                        r.dataset(),
                                        m.id(),
                                        m.name(),
                                        m.function(),
                                        m.field(),
                                        m.denominator(),
                                        m.unit(),
                                        m.dateField(),
                                        m.grain(),
                                        m.completeThrough(),
                                        m.denominatorThrough(),
                                        m.description(),
                                        m.timeZone(),
                                        m.currency()));
                    }
                }
            }
            return paginate(list, page, pageSize);
        }

        @Override
        public List<String> listReleaseNamespaces(String service) {
            return memReleases.values().stream()
                    .filter(r -> service == null || service.isBlank() || service.equals(r.service()))
                    .map(Release::namespace)
                    .distinct()
                    .sorted()
                    .toList();
        }

        @Override
        public Map<String, Object> catalogStats() {
            long pub = memReleases.values().stream().filter(Release::published).count();
            long mets = memReleases.values().stream().mapToLong(r -> r.metrics().size()).sum();
            return Map.of("releases", memReleases.size(), "published", pub, "metrics", mets);
        }

        @Override
        public List<String> getGrants(String binding) {
            return memGrants.getOrDefault(binding, List.of());
        }

        @Override
        public int countGrants(String binding) {
            return memGrants.getOrDefault(binding, List.of()).size();
        }

        @Override
        public boolean hasGrant(String binding, String dataset) {
            return memGrants.getOrDefault(binding, List.of()).contains(dataset);
        }

        @Override
        public List<String> listGrantBindingsForDataset(String service, String dataset) {
            return memGrants.entrySet().stream()
                    .filter(e -> e.getKey().endsWith("/" + service) && e.getValue().contains(dataset))
                    .map(Map.Entry::getKey)
                    .toList();
        }

        @Override
        public List<String> listGrantedDatabases(String binding, String service) {
            return getReleases(service, getGrants(binding)).stream()
                    .filter(Release::published)
                    .map(Release::namespace)
                    .distinct()
                    .toList();
        }

        @Override
        public Page<String> listGrantedTables(
                String binding, String service, String namespace, String prefix, int page, int pageSize) {
            var all =
                    getReleases(service, getGrants(binding)).stream()
                            .filter(Release::published)
                            .filter(r -> r.namespace().equals(namespace))
                            .map(Release::table)
                            .filter(t -> prefix == null || prefix.isBlank() || t.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT)))
                            .sorted()
                            .toList();
            return paginate(all, page, pageSize);
        }

        @Override
        public Page<Release> searchGrantedCatalog(
                String binding, String service, String query, int page, int pageSize) {
            String q = query == null ? "" : query.toLowerCase(Locale.ROOT);
            var all =
                    getReleases(service, getGrants(binding)).stream()
                            .filter(Release::published)
                            .filter(
                                    r ->
                                            q.isBlank()
                                                    || (r.dataset() + " " + r.metrics() + " " + r.columns())
                                                            .toLowerCase(Locale.ROOT)
                                                            .contains(q))
                            .toList();
            return paginate(all, page, pageSize);
        }

        @Override
        public String grantsDigest(String binding, String service) {
            var list =
                    getReleases(service, getGrants(binding)).stream()
                            .filter(Release::published)
                            .sorted(Comparator.comparing(Release::dataset))
                            .map(r -> r.dataset() + ":" + r.version())
                            .toList();
            return Secrets.digest(String.join("|", list));
        }

        @Override
        public List<Release> listAllReleases() {
            return List.copyOf(memReleases.values());
        }

        @Override
        public Map<String, List<String>> listAllGrants() {
            return Map.copyOf(memGrants);
        }

        @Override
        public Map<String, Object> queryReleaseSubgraph(
                String service, String anchor, int upDepth, int downDepth, int maxNodes) {
            return Map.of("service", service, "anchor", anchor, "nodes", List.of(), "edges", List.of());
        }

        @Override
        public Map<String, Object> lineageSummary(String service) {
            return Map.of("service", service, "nodes", 0, "edges", 0);
        }

        @Override
        public Page<Map<String, Object>> searchLineageNodes(
                String service, String schema, String kind, String q, int page, int pageSize) {
            return new Page<>(List.of(), 0, page, pageSize);
        }

        @Override
        public Map<String, Object> queryLineageSubgraph(
                String service, String anchor, int upDepth, int downDepth, boolean includeFk, int maxNodes) {
            return Map.of("service", service, "anchor", anchor, "nodes", List.of(), "edges", List.of());
        }

        @Override
        public void putRelease(Release r) {
            memReleases.put(r.service() + "/" + r.dataset(), r);
        }

        @Override
        public void replaceGrants(String binding, String service, List<String> datasets) {
            if (datasets == null || datasets.isEmpty()) memGrants.remove(binding);
            else memGrants.put(binding, List.copyOf(datasets));
        }

        @Override
        public void removeDatasetFromGrants(String service, String dataset) {
            memGrants.replaceAll(
                    (k, v) ->
                            k.endsWith("/" + service)
                                    ? v.stream().filter(d -> !d.equals(dataset)).toList()
                                    : v);
            memGrants.entrySet().removeIf(e -> e.getValue().isEmpty());
        }

        @Override
        public void removeGrantsForBinding(String binding) {
            memGrants.remove(binding);
        }

        @Override
        public void removeGrantsByUser(String user) {
            memGrants.keySet().removeIf(k -> k.startsWith(user + "/"));
        }

        @Override
        public void saveLineage(String service, Map<String, Object> report) {}

        private static <T> Page<T> paginate(List<T> all, int page, int pageSize) {
            int ps = Math.max(1, Math.min(200, pageSize));
            int p = Math.max(1, page);
            int from = Math.min((p - 1) * ps, all.size());
            int to = Math.min(from + ps, all.size());
            return new Page<>(all.subList(from, to), all.size(), p, ps);
        }
    }
}
