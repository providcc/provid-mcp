package cc.provid.mcp.api;

import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.application.DataActors;
import cc.provid.mcp.data.application.Directories;
import cc.provid.mcp.data.application.ManagedAccess;
import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.platform.AuthService;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.platform.RequestActor;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.DialectRegistry;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;

import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/data")
public class DataAdminController {
    private final StateStore store;
    private final WarehouseAdapter warehouse;
    private final DialectRegistry dialects;
    private final Directories directories;
    private final ManagedAccess managed;
    private final DataActors actors;
    private final AuthService platformAuth;

    public DataAdminController(
            StateStore store,
            WarehouseAdapter warehouse,
            DialectRegistry dialects,
            ManagedAccess managed,
            Directories directories,
            DataActors actors,
            AuthService platformAuth) {
        this.dialects = dialects;
        this.directories = directories;
        this.managed = managed;
        this.actors = actors;
        this.platformAuth = platformAuth;
        this.store = store;
        this.warehouse = warehouse;
    }

    @GetMapping("/state")
    Map<String, Object> state(@RequestHeader(value = "Authorization", required = false) String header) {
        var actor = admin(header);
        return store.readCatalog(
                (s, cat) -> {
                    var out = new LinkedHashMap<String, Object>();
                    out.put("user", actor.user());
                    out.put("admin", actor.admin());
                    out.put(
                            "services",
                            s.sources.keySet().stream()
                                    .filter(k -> s.bindings.containsKey(actor.user() + "/" + k))
                                    .toList());
                    if (actor.admin()) {
                                                out.put("dialects", dialects.capabilities());
                        out.put(
                                "users",
                                s.users.entrySet().stream()
                                        .map(
                                                e ->
                                                        Map.of(
                                                                "name",
                                                                e.getKey(),
                                                                "enabled",
                                                                e.getValue().enabled(),
                                                                "admin",
                                                                e.getValue().admin()))
                                        .toList());
                        out.put("sources", s.sources);
                        out.put("catalogStats", cat.catalogStats());
                        out.put(
                                "principals",
                                s.principals.entrySet().stream()
                                        .map(
                                                e ->
                                                        Map.of(
                                                                "id",
                                                                e.getKey(),
                                                                "service",
                                                                e.getValue().service(),
                                                                "login",
                                                                e.getValue().login(),
                                                                "region",
                                                                e.getValue().region(),
                                                                "detail",
                                                                e.getValue().detail(),
                                                                "scopes",
                                                                e.getValue().scopes(),
                                                                "compat",
                                                                e.getValue().compat(),
                                                                "version",
                                                                e.getValue().version()))
                                        .toList());
                        out.put("managed", managed.enabled());
                        out.put("changes", s.changes);
                        out.put("bindings", s.bindings);
                        out.put("events", store.audit(100));
                        out.put("alerts", s.alerts.values());
                    }
                    return out;
                });
    }

    @GetMapping("/releases")
    public Page<ReleaseSummary> releases(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam(defaultValue = "") String service,
            @RequestParam(defaultValue = "") String namespace,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) Boolean published,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        admin(header);
        return store.readCatalog(
                (s, cat) -> cat.listReleases(service, namespace, q, published, page, pageSize));
    }

    @GetMapping("/releases/{service}/namespaces")
    public List<String> releaseNamespaces(
            @RequestHeader(value = "Authorization", required = false) String header, @PathVariable String service) {
        admin(header);
        String svc = "ALL".equalsIgnoreCase(service) ? "" : id(service);
        return store.readCatalog((s, cat) -> cat.listReleaseNamespaces(svc));
    }

    @GetMapping("/releases/{service}/detail")
    public Map<String, Object> releaseDetail(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestParam String dataset) {
        admin(header);
        id(service);
        return store.readCatalog(
                (s, cat) -> {
                    var release = cat.getRelease(service, dataset).orElse(null);
                    require(release != null, "UNKNOWN_DATASET");
                    var authorized = new ArrayList<Map<String, Object>>();
                    for (String binding : cat.listGrantBindingsForDataset(service, dataset)) {
                        String user = binding.substring(0, binding.indexOf('/'));
                        String pid = s.bindings.get(binding);
                        var principal = pid == null ? null : s.principals.get(pid);
                        authorized.add(
                                Map.of(
                                        "user",
                                        user,
                                        "principalId",
                                        pid == null ? "-" : pid,
                                        "region",
                                        principal == null ? "-" : principal.region(),
                                        "login",
                                        principal == null ? "-" : principal.login()));
                    }
                    return Map.of("release", release, "authorized", authorized);
                });
    }

    @GetMapping("/metrics/catalog")
    public Page<MetricEntry> metricCatalog(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam(defaultValue = "") String service,
            @RequestParam(defaultValue = "") String dataset,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        admin(header);
        return store.readCatalog((s, cat) -> cat.listMetrics(service, dataset, q, page, pageSize));
    }

    @PostMapping("/alerts/{id}/resolve")
    void resolve(@RequestHeader(value = "Authorization", required = false) String header, @PathVariable String id) {
        var actor = admin(header);
        store.write(
                s -> {
                    var e =
                            s.alerts.entrySet().stream()
                                    .filter(x -> x.getValue().id().equals(id))
                                    .findFirst()
                                    .orElseThrow(() -> new Problem(404, "UNKNOWN_ALERT"));
                    var v = e.getValue();
                    e.setValue(
                            new Alert(
                                    v.id(),
                                    v.kind(),
                                    v.source(),
                                    v.first(),
                                    v.last(),
                                    v.count(),
                                    true));
                    s.change(actor.user(), "alert.resolve:" + id);
                    return null;
                });
    }

    @GetMapping("/audit")
    List<Event> audit(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam(defaultValue = "") String user,
            @RequestParam(defaultValue = "") String service,
            @RequestParam(defaultValue = "") String request,
            @RequestParam(defaultValue = "") String beforeId,
            @RequestParam(defaultValue = "0") long from,
            @RequestParam(defaultValue = "9223372036854775807") long before) {
        admin(header);
        return store.audit(10000).stream()
                .filter(
                        e ->
                                (user.isBlank() || e.user().equals(user))
                                        && (service.isBlank() || e.service().equals(service))
                                        && (request.isBlank() || e.id().equals(request))
                                        && e.time() >= from
                                        && (e.time() < before
                                                || (e.time() == before
                                                        && e.id().compareTo(beforeId) < 0)))
                .limit(100)
                .toList();
    }

    @GetMapping("/metrics")
    Map<String, Object> metrics(@RequestHeader(value = "Authorization", required = false) String header) {
        admin(header);
        var events = store.audit(1000);
        return Map.of(
                "sampleSize",
                events.size(),
                "latencyMs",
                events.stream().mapToLong(Event::elapsedMs).summaryStatistics().getAverage(),
                "outcomes",
                events.stream()
                        .collect(
                                java.util.stream.Collectors.groupingBy(
                                        Event::outcome, java.util.stream.Collectors.counting())),
                "warehouse",
                warehouse.stats(),
                "health",
                store.read(
                        s -> {
                            var sources = new TreeMap<String, String>();
                            for (var service : s.sources.keySet()) {
                                var event =
                                        events.stream()
                                                .filter(
                                                        e ->
                                                                service.equals(e.service())
                                                                        && Set.of(
                                                                                        "run_select",
                                                                                        "query_metrics")
                                                                                .contains(
                                                                                        e.action())
                                                                        && Set.of(
                                                                                        "OK",
                                                                                        "WAREHOUSE_UNAVAILABLE",
                                                                                        "QUERY_TIMEOUT")
                                                                                .contains(
                                                                                        e
                                                                                                .outcome()))
                                                .findFirst();
                                sources.put(
                                        service,
                                        event.map(e -> e.outcome() + "@" + e.time())
                                                .orElse("UNKNOWN"));
                            }
                            var directories = new TreeMap<String, String>();
                            for (var key : s.directories.keySet()) {
                                var snap = s.snapshots.get(key);
                                directories.put(
                                        key,
                                        s.syncFailed.contains(key)
                                                ? "FAILED"
                                                : snap == null
                                                        ? "PENDING"
                                                        : snap.time() + 86400 <= Auth.now()
                                                                ? "STALE"
                                                                : "OK");
                            }
                            return Map.of(
                                    "state",
                                    "ready",
                                    "lastQueries",
                                    sources,
                                    "directories",
                                    directories);
                        }));
    }

    static void expected(long current, long supplied) {
        if (current != supplied) throw new Problem(409, "VERSION_CONFLICT");
    }

    @PutMapping("/sources/{service}")
    public void source(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestBody Source data) {
        var actor = admin(header);
        id(service);
        id(data.database());
        require(
                dialects.kinds().contains(data.kind())
                        && data.port() > 0
                        && data.port() < 65536
                        && data.host() != null
                        && data.host().matches("[A-Za-z0-9.-]{1,253}"),
                "INVALID_SOURCE");
        store.write(
                s -> {
                    var old = s.sources.get(service);
                    expected(old == null ? 0 : old.version(), data.version());
                    if (old != null
                            && s.principals.values().stream()
                                    .anyMatch(p -> p.service().equals(service)))
                        throw new Problem(409, "SOURCE_IN_USE");
                    s.sources.put(
                            service,
                            new Source(
                                    data.kind(),
                                    data.host(),
                                    data.port(),
                                    data.database(),
                                    data.version() + 1));
                    s.change(actor.user(), "source:" + service);
                    return null;
                });
        warehouse.invalidate(service, null);
    }

    public record Inspection(String login, String password) {}

    public record LineageQuery(String login, String password, String db) {}

    @PostMapping("/sources/{service}/inspect")
    Map<String, Object> inspect(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestBody Inspection input) {
        var actor = admin(header);
        var source = store.read(s -> s.sources.get(service));
        require(
                source != null && input.password() != null && !input.password().isBlank(),
                "INVALID_SOURCE");
        var report = warehouse.inspect(source, id(input.login()), input.password());
        store.write(
                s -> {
                    allowed(
                            source.equals(s.sources.get(service))
                                    && actor.admin());
                    s.change(actor.user(), "inspect:" + service);
                    return null;
                });
        return report;
    }

    @PostMapping("/sources/{service}/lineage")
    @SuppressWarnings("unchecked")
    Map<String, Object> lineage(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestBody LineageQuery input) {
        var actor = admin(header);
        var source = store.read(s -> s.sources.get(service));
        require(
                source != null && input.password() != null && !input.password().isBlank(),
                "INVALID_SOURCE");
        require(
                input.db() == null
                        || input.db().isBlank()
                        || "*".equals(input.db())
                        || input.db().matches("[A-Za-z_][A-Za-z_0-9-]{0,62}"),
                "INVALID_IDENTIFIER");
        var raw = warehouse.lineage(source, id(input.login()), input.password(), input.db());
        var summary =
                store.writeCatalog(
                        (s, cat) -> {
                            allowed(
                                    source.equals(s.sources.get(service))
                                            && actor.admin());
                            cat.saveLineage(service, raw);
                            s.change(actor.user(), "lineage:" + service);
                            return cat.lineageSummary(service);
                        });
        var result = new LinkedHashMap<String, Object>();
        result.put("service", service);
        result.put("kind", raw.get("kind"));
        result.put("database", raw.get("database"));
        result.put("generatedAt", raw.get("generatedAt"));
        result.put("truncated", raw.get("truncated"));
        result.put("stats", raw.get("stats"));
        result.put("summary", summary);
        var nodes = (List<Map<String, Object>>) raw.getOrDefault("nodes", List.of());
        if (nodes.size() <= 150) {
            result.put("nodes", nodes);
            result.put("edges", raw.getOrDefault("edges", List.of()));
        }
        return result;
    }

    @GetMapping("/lineage/summary")
    public Map<String, Object> lineageSummary(
            @RequestHeader(value = "Authorization", required = false) String header, @RequestParam String service) {
        admin(header);
        return store.readCatalog((s, cat) -> cat.lineageSummary(id(service)));
    }

    @GetMapping("/lineage/nodes")
    public Page<Map<String, Object>> lineageNodes(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam String service,
            @RequestParam(defaultValue = "") String schema,
            @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "governed") String mode,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "30") int pageSize) {
        admin(header);
        if ("live".equals(mode)) {
            return store.readCatalog(
                    (s, cat) -> cat.searchLineageNodes(id(service), schema, kind, q, page, pageSize));
        }
        String svc = "ALL".equalsIgnoreCase(service) ? "" : id(service);
        return store.readCatalog(
                (s, cat) -> {
                    var res = cat.listReleases(svc, schema, q, null, page, pageSize);
                    var mapped =
                            res.items().stream()
                                    .map(
                                            r -> {
                                                var m = new LinkedHashMap<String, Object>();
                                                m.put("id", r.dataset());
                                                m.put("service", r.service());
                                                m.put("schema", r.namespace());
                                                m.put("table", r.table());
                                                m.put("kind", "RELEASE");
                                                m.put("published", r.published());
                                                m.put("metricCount", r.metricCount());
                                                m.put("upCount", r.upstreams().size());
                                                return (Map<String, Object>) m;
                                            })
                                    .toList();
                    return new Page<>(mapped, res.total(), res.page(), res.pageSize());
                });
    }

    @GetMapping("/lineage/subgraph")
    public Map<String, Object> lineageSubgraph(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestParam String service,
            @RequestParam String anchor,
            @RequestParam(defaultValue = "governed") String mode,
            @RequestParam(defaultValue = "2") int up,
            @RequestParam(defaultValue = "2") int down,
            @RequestParam(defaultValue = "true") boolean includeFk) {
        admin(header);
        id(service);
        return store.readCatalog(
                (s, cat) ->
                        "live".equals(mode)
                                ? cat.queryLineageSubgraph(service, anchor, up, down, includeFk, 160)
                                : cat.queryReleaseSubgraph(service, anchor, up, down, 160));
    }

    private static void validateReleaseStructure(String service, Release r) {
        id(r.namespace());
        id(r.table());
        require(
                service.equals(r.service())
                        && r.dataset().equals(r.namespace() + "." + r.table())
                        && !r.metrics().isEmpty()
                        && r.columns().size() <= 512
                        && Set.copyOf(r.columns()).size() == r.columns().size(),
                "INVALID_RELEASE");
        r.columns().forEach(Problem::id);
        if (r.scopeColumn() != null && !r.scopeColumn().isBlank()) {
            id(r.scopeColumn());
            require(r.columns().contains(r.scopeColumn()), "INVALID_SCOPE_COLUMN");
        }
        require(
                r.columns().containsAll(r.comments().keySet())
                        && r.upstreams().size() <= 64
                        && !r.upstreams().contains(r.dataset())
                        && r.upstreams().stream().distinct().count() == r.upstreams().size(),
                "INVALID_METADATA");
        require(!r.columns().contains("__dm_rank"), "RESERVED_COLUMN");
        if (r.primaryKey() != null)
            require(r.columns().contains(r.primaryKey()), "INVALID_PRIMARY_KEY");
        if (r.dataVersion() != null) require(!r.dataVersion().isBlank(), "INVALID_BATCH");
        var ids = new HashSet<String>();
        for (var metric : r.metrics()) {
            metric.validate(r.columns());
            require(ids.add(metric.id()), "DUPLICATE_METRIC");
        }
    }

    private void validateReleaseSource(Release r, Source src) {
        require(
                r.effectiveScopeColumn() != null || dialects.require(src.kind()).supportsCompatMode(),
                "INVALID_RELEASE");
    }

    private static List<String> applyRelease(
            State s, CatalogWrite cat, String service, Release r, Release old, long baseVersion) {
        var next = r.version(baseVersion + 1);
        if (next.equals(old)) return null;
        var revokedUsers = new ArrayList<String>();
        if (old != null
                && (!old.columns().equals(next.columns())
                        || !old.dataset().equals(next.dataset())
                        || !old.metrics().equals(next.metrics())
                        || !Objects.equals(
                                old.effectiveScopeColumn(), next.effectiveScopeColumn()))) {
            var affectedBindings = cat.listGrantBindingsForDataset(service, next.dataset());
            for (String binding : affectedBindings) {
                String user = binding.substring(0, binding.indexOf('/'));
                revokedUsers.add(user);
                s.bumpUserVersion(user);
            }
            cat.removeDatasetFromGrants(service, next.dataset());
            for (String binding : affectedBindings) {
                if (cat.countGrants(binding) == 0) s.bindings.remove(binding);
            }
        }
        cat.putRelease(next);
        return revokedUsers;
    }

    private static List<String> removeBindingsByPrincipal(
            State s, CatalogWrite cat, String pid) {
        var users = new ArrayList<String>();
        var toRemove = new ArrayList<String>();
        for (var e : s.bindings.entrySet()) {
            if (pid.equals(e.getValue())) {
                String binding = e.getKey();
                toRemove.add(binding);
                String user = binding.substring(0, binding.indexOf('/'));
                users.add(user);
                s.bumpUserVersion(user);
            }
        }
        for (String binding : toRemove) {
            s.bindings.remove(binding);
            cat.removeGrantsForBinding(binding);
        }
        return users;
    }

    @PutMapping("/releases/{service}")
    public void publish(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestBody Release r) {
        var actor = admin(header);
        validateReleaseStructure(service, r);
        var affected =
                store.writeCatalog(
                        (s, cat) -> {
                            var src = s.sources.get(service);
                            require(src != null, "UNKNOWN_SOURCE");
                            validateReleaseSource(r, src);
                            require(
                                    s.changes.keySet().stream()
                                            .noneMatch(
                                                    k ->
                                                            s.principals
                                                                    .get(k)
                                                                    .service()
                                                                    .equals(service)),
                                    "CHANGE_IN_PROGRESS");
                            if (!r.upstreams().isEmpty()) {
                                var found = cat.existingDatasets(service, r.upstreams());
                                require(found.containsAll(r.upstreams()), "UNKNOWN_UPSTREAM");
                            }
                            var old = cat.getRelease(service, r.dataset()).orElse(null);
                            if (r.version(r.version() + 1).equals(old)) return List.<String>of();
                            expected(old == null ? 0 : old.version(), r.version());
                            var revokedUsers = applyRelease(s, cat, service, r, old, r.version());
                            s.change(actor.user(), "publish:" + service + ":" + r.published());
                            return revokedUsers == null ? List.<String>of() : revokedUsers;
                        });
        affected.forEach(warehouse::cancel);
        warehouse.invalidate(service, null);
    }

    @PostMapping("/releases/{service}/import")
    public Map<String, Object> importReleases(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String service,
            @RequestBody List<Release> items) {
        var actor = admin(header);
        require(items != null && !items.isEmpty() && items.size() <= 2000, "INVALID_RELEASE");
        var batchDatasets = new HashSet<String>(items.size());
        var externalUpstreams = new HashSet<String>();
        for (var r : items) {
            validateReleaseStructure(service, r);
            require(batchDatasets.add(r.dataset()), "DUPLICATE_RELEASE");
        }
        for (var r : items) {
            for (String u : r.upstreams()) if (!batchDatasets.contains(u)) externalUpstreams.add(u);
        }
        var outcome =
                store.writeCatalog(
                        (s, cat) -> {
                            var src = s.sources.get(service);
                            require(src != null, "UNKNOWN_SOURCE");
                            require(
                                    s.changes.keySet().stream()
                                            .noneMatch(
                                                    k ->
                                                            s.principals
                                                                    .get(k)
                                                                    .service()
                                                                    .equals(service)),
                                    "CHANGE_IN_PROGRESS");
                            for (var r : items) validateReleaseSource(r, src);
                            if (!externalUpstreams.isEmpty()) {
                                var found = cat.existingDatasets(service, externalUpstreams);
                                require(found.containsAll(externalUpstreams), "UNKNOWN_UPSTREAM");
                            }
                            var existingMap = new HashMap<String, Release>();
                            for (Release cur : cat.getReleases(service, batchDatasets))
                                existingMap.put(cur.dataset(), cur);
                            var affectedUsers = new LinkedHashSet<String>();
                            int imported = 0;
                            int skipped = 0;
                            for (var r : items) {
                                var old = existingMap.get(r.dataset());
                                long baseVersion =
                                        (r.version() == 0 && old != null)
                                                ? old.version()
                                                : r.version();
                                if (old != null && r.version(old.version()).equals(old)) {
                                    skipped++;
                                    continue;
                                }
                                expected(old == null ? 0 : old.version(), baseVersion);
                                var revoked = applyRelease(s, cat, service, r, old, baseVersion);
                                if (revoked == null) {
                                    skipped++;
                                } else {
                                    imported++;
                                    affectedUsers.addAll(revoked);
                                }
                            }
                            if (imported > 0)
                                s.change(actor.user(), "import:" + service + ":" + imported);
                            return Map.entry(
                                    Map.<String, Object>of(
                                            "service",
                                            service,
                                            "imported",
                                            imported,
                                            "skipped",
                                            skipped,
                                            "total",
                                            items.size()),
                                    List.copyOf(affectedUsers));
                        });
        outcome.getValue().forEach(warehouse::cancel);
        warehouse.invalidate(service, null);
        return outcome.getKey();
    }

    @PutMapping("/principals/{pid}")
    public void principal(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String pid,
            @RequestBody Principal p) {
        var actor = admin(header);
        id(pid);
        id(p.service());
        id(p.login());
        if (p.compat()) {
            require(
                    p.region() != null
                            && !p.region().isBlank()
                            && p.region().length() <= 64
                            && !p.region().chars().anyMatch(Character::isISOControl),
                    "INVALID_SCOPE");
        } else {
            id(p.region());
        }
        require(p.password() != null && !p.password().isBlank(), "PASSWORD_REQUIRED");
        var affected =
                store.writeCatalog(
                        (s, cat) -> {
                            var src = s.sources.get(p.service());
                            require(src != null, "UNKNOWN_SOURCE");
                            require(
                                    !p.compat() || dialects.require(src.kind()).supportsCompatMode(),
                                    "COMPAT_MODE_NOT_APPLICABLE");
                            require(
                                    !s.changes.containsKey(pid)
                                            && s.changes.keySet().stream()
                                                    .noneMatch(
                                                            k ->
                                                                    s.principals
                                                                            .get(k)
                                                                            .login()
                                                                            .equals(p.login())),
                                    "CHANGE_IN_PROGRESS");
                            if (!p.scopes().isEmpty()) {
                                var scopedReleases =
                                        new HashMap<String, Release>();
                                for (Release rel :
                                        cat.getReleases(p.service(), p.scopes().keySet()))
                                    scopedReleases.put(rel.dataset(), rel);
                                for (var dataset : p.scopes().keySet()) {
                                    var release = scopedReleases.get(dataset);
                                    require(release != null, "INVALID_DATASET");
                                    p.visible(release);
                                }
                            }
                            var old = s.principals.get(pid);
                            expected(old == null ? 0 : old.version(), p.version());
                            var users = new ArrayList<String>();
                            if (old != null) {
                                require(p.service().equals(old.service()), "IMMUTABLE_SERVICE");
                                if (!p.login().equals(old.login())
                                        || !p.region().equals(old.region())
                                        || p.detail() != old.detail()
                                        || p.compat() != old.compat()
                                        || !p.scopes().equals(old.scopes())) {
                                    users.addAll(removeBindingsByPrincipal(s, cat, pid));
                                }
                            }
                            s.principals.put(
                                    pid,
                                    new Principal(
                                            p.service(),
                                            p.login(),
                                            p.password(),
                                            p.region(),
                                            p.detail(),
                                            p.version() + 1,
                                            p.scopes(),
                                            p.compat()));
                            s.change(actor.user(), "principal:" + pid);
                            return users;
                        });
        affected.forEach(warehouse::cancel);
        warehouse.invalidate(p.service(), pid);
    }

    @DeleteMapping("/principals/{pid}")
    public void revokePrincipal(
            @RequestHeader(value = "Authorization", required = false) String header, @PathVariable String pid) {
        var actor = admin(header);
        var affected =
                store.writeCatalog(
                        (s, cat) -> {
                            require(!s.changes.containsKey(pid), "CHANGE_IN_PROGRESS");
                            var principal = s.principals.remove(pid);
                            require(principal != null, "UNKNOWN_PRINCIPAL");
                            var users = removeBindingsByPrincipal(s, cat, pid);
                            s.change(actor.user(), "revoke:" + pid);
                            return Map.entry(principal.service(), users);
                        });
        affected.getValue().forEach(warehouse::cancel);
        warehouse.invalidate(affected.getKey(), pid);
    }

    @PutMapping("/directories/{key}")
    void configure(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String key,
            @RequestBody DirectorySource source) {
        directories.configure(admin(header).user(), key, source);
    }

    @PostMapping("/directories/{key}/sync")
    void sync(@RequestHeader(value = "Authorization", required = false) String header, @PathVariable String key) {
        directories.sync(admin(header).user(), key);
    }

    @PutMapping("/directory-links")
    void link(
            @RequestHeader(value = "Authorization", required = false) String header,
            @RequestBody DirectoryLink input) {
        directories.link(admin(header).user(), input);
    }

    @PostMapping("/directories/{key}/events")
    void event(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String key,
            @RequestBody Directories.ChangeEvent event) {
        directories.receive(key, header, event);
    }

    public record Reentry(DirectoryLink link, String password) {}

    @PostMapping("/directory-links/reinstate")
    void reinstate(@RequestHeader(value = "Authorization", required = false) String header, @RequestBody Reentry input) {
        directories.reinstate(admin(header), input.link(), platformAuth.hash(input.password()));
    }

    @GetMapping("/directories")
    Object listDirectories(@RequestHeader(value = "Authorization", required = false) String header) {
        admin(header);
        return store.read(
                s ->
                        s.directories.entrySet().stream()
                                .map(
                                        entry -> {
                                            var v = entry.getValue();
                                            String id = entry.getKey();
                                            var snapshot = s.snapshots.get(id);
                                            return Map.of(
                                                    "id",
                                                    id,
                                                    "vendor",
                                                    v.vendor(),
                                                    "organization",
                                                    v.organization(),
                                                    "version",
                                                    v.version(),
                                                    "sequence",
                                                    s.eventSequence.getOrDefault(id, 0L),
                                                    "failed",
                                                    s.syncFailed.contains(id),
                                                    "snapshot",
                                                    snapshot == null ? Map.of() : snapshot,
                                                    "links",
                                                    s.links.values().stream()
                                                            .filter(l -> id.equals(l.source()))
                                                            .toList());
                                        })
                                .toList());
    }

    public record ChangeRequest(String region, String fingerprint, List<String> columns) {}

    @PostMapping("/policies/{pid}/preview")
    Object preview(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String pid,
            @RequestBody ChangeRequest input) {
        return managed.preview(admin(header), id(pid), id(input.region()), input.columns());
    }

    @PostMapping("/policies/{pid}/apply")
    void apply(
            @RequestHeader(value = "Authorization", required = false) String header,
            @PathVariable String pid,
            @RequestBody ChangeRequest input) {
        managed.apply(admin(header), id(pid), input.region(), input.fingerprint(), input.columns());
    }

    public record Binding(String user, String service, String principal, List<String> datasets) {}

    @PutMapping("/bindings")
    public void bind(@RequestHeader(value = "Authorization", required = false) String header, @RequestBody Binding b) {
        var actor = admin(header);
        require(b.user() != null && b.user().matches("[A-Za-z_][A-Za-z0-9_.-]{0,62}"), "INVALID_IDENTIFIER");
        String key = b.user() + "/" + id(b.service());
        List<Access> candidates =
                b.principal() == null
                        ? List.of()
                        : store.readCatalog(
                                (s, cat) -> {
                                    var p = s.principals.get(b.principal());
                                    allowed(
                                            p != null
                                                    && p.service().equals(b.service())
                                                    && s.directoryAvailable(
                                                            b.user(), Auth.now()));
                                    var ids = b.datasets();
                                    List<Release> selected;
                                    if (ids == null) {
                                        var page =
                                                cat.listReleases(
                                                        b.service(), "", "", true, 1, 2);
                                        require(page.total() == 1, "DATASETS_REQUIRED");
                                        selected =
                                                cat.getReleases(
                                                        b.service(),
                                                        List.of(page.items().getFirst().dataset()));
                                    } else {
                                        selected =
                                                cat.getReleases(b.service(), ids).stream()
                                                        .filter(Release::published)
                                                        .toList();
                                        require(
                                                !selected.isEmpty()
                                                        && Set.copyOf(ids).size() == selected.size(),
                                                "INVALID_DATASET");
                                    }
                                    return selected.stream()
                                            .map(
                                                    r ->
                                                            new Access(
                                                                    actor,
                                                                    s.sources.get(b.service()),
                                                                    b.principal(),
                                                                    p,
                                                                    r))
                                            .toList();
                                });
        for (var a : candidates)
            warehouse.verify(
                    new Access(
                            actor,
                            a.source(),
                            a.principalId(),
                            a.principal(),
                            a.principal().visible(a.release())));
        store.writeCatalog(
                (s, cat) -> {
                    allowed(actor.admin());
                    if (b.principal() == null) {
                        s.bindings.remove(key);
                        cat.removeGrantsForBinding(key);
                    } else {
                        var p = s.principals.get(b.principal());
                        allowed(
                                p != null
                                        && s.users.containsKey(b.user())
                                        && s.users.get(b.user()).enabled()
                                        && s.directoryAvailable(b.user(), Auth.now()));
                        var currentReleases = new HashMap<String, Release>();
                        for (Release cur :
                                cat.getReleases(
                                        b.service(),
                                        candidates.stream()
                                                .map(a -> a.release().dataset())
                                                .toList()))
                            currentReleases.put(cur.dataset(), cur);
                        for (var candidate : candidates)
                            allowed(
                                    !s.changes.containsKey(b.principal())
                                            && p.equals(candidate.principal())
                                            && candidate.source().equals(s.sources.get(b.service()))
                                            && candidate
                                                    .release()
                                                    .equals(
                                                            currentReleases.get(
                                                                    candidate
                                                                            .release()
                                                                            .dataset())));
                        s.bindings.put(key, b.principal());
                        cat.replaceGrants(
                                key,
                                b.service(),
                                candidates.stream().map(a -> a.release().dataset()).toList());
                    }
                    var u = s.users.get(b.user());
                    require(u != null, "UNKNOWN_USER");
                    s.bumpUserVersion(b.user());
                    s.change(actor.user(), "bind:" + key + ":" + b.principal());
                    return null;
                });
        warehouse.cancel(b.user());
    }

    private Auth.Identity admin(String ignoredHeader) {
        var user = RequestActor.requireAdmin();
        return actors.admin(user.name());
    }
}
