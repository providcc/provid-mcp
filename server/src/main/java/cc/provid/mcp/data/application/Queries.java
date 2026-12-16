package cc.provid.mcp.data.application;

import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.data.core.Cursor;
import cc.provid.mcp.data.core.Metric;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.BooleanSupplier;

@Service
public final class Queries {
    private final StateStore store;
    private final WarehouseAdapter warehouse;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private final DataActors actors;

    @Value("${provid-mcp.data.query-ms:20000}")
    private long deadlineMs = 20000;

    private record Receipt(String subject, Map<String,Object> args, String digest, long expires) {}

    private String digest(Map<String,Object> data) {
        try {
            var content = new TreeMap<>(data);
            content.remove("request_id");
            content.remove("trace_id");
            return Secrets.digest(StateStore.JSON.writeValueAsString(content));
        } catch (Exception e) {
            throw new Problem(500, "RECEIPT_FAILED");
        }
    }

    /** In-process source verification: receipts persist in SQLite across restarts. */
    public boolean verifyReceipt(String trace, String subject, String service,
                                 String dataset, String field, String value) {
        Receipt receipt = loadReceipt(trace);
        if (receipt == null || receipt.expires <= Auth.now() || !receipt.subject.equals(subject))
            return false;
        Auth.Identity actor;
        try {
            actor = actors.caller(subject, true);
        } catch (RuntimeException e) {
            return false;
        }
        // Re-run through normal authorization, SQL validation, audit and row isolation.
        var fresh = query(actor, "run_select", receipt.args, () -> true, false);
        return receipt.expires > Auth.now() && receipt.digest.equals(digest(fresh))
                && Objects.equals(service, fresh.get("serviceId"))
                && Objects.equals(dataset, fresh.get("dataset_id"))
                && fresh.get("rows") instanceof List<?> rows && rows.size() == 1
                && rows.getFirst() instanceof Map<?,?> row && row.get(field) != null
                && row.get(field).toString().equals(value);
    }

    private void saveReceipt(String trace, String subject, Map<String,Object> args, String digest, long expires) {
        try {
            long now = Auth.now();
            jdbc.update("DELETE FROM query_receipts WHERE expires<=?", now);
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM query_receipts", Integer.class);
            if (count != null && count >= 2048)
                jdbc.update("DELETE FROM query_receipts WHERE trace_id IN (SELECT trace_id FROM query_receipts ORDER BY created_at ASC LIMIT ?)",
                        Math.max(1, count - 2047));
            jdbc.update("INSERT OR REPLACE INTO query_receipts(trace_id,subject,args_json,digest,expires,created_at) VALUES(?,?,?,?,?,?)",
                    trace, subject, json.writeValueAsString(args), digest, expires, System.currentTimeMillis());
        } catch (Exception e) {
            throw new Problem(500, "RECEIPT_FAILED");
        }
    }

    private Receipt loadReceipt(String trace) {
        if (trace == null || trace.isBlank()) return null;
        var rows = jdbc.query("SELECT subject,args_json,digest,expires FROM query_receipts WHERE trace_id=?",
                (rs, i) -> {
                    try {
                        Map<String,Object> args = json.readValue(rs.getString(2), new TypeReference<Map<String,Object>>() {});
                        return new Receipt(rs.getString(1), args, rs.getString(3), rs.getLong(4));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, trace);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Queries(StateStore store, WarehouseAdapter warehouse, ObjectMapper json,
                   JdbcTemplate jdbc, DataActors actors) {
        this.json = json;
        this.store = store;
        this.warehouse = warehouse;
        this.jdbc = jdbc;
        this.actors = actors;
    }

    public Map<String, Object> call(
            Auth.Identity actor,
            String toolName,
            Map<String, Object> args,
            BooleanSupplier connected) {
        return query(actor, toolName, args, connected, true);
    }

    private Map<String,Object> query(Auth.Identity actor, String toolName, Map<String,Object> args,
                                    BooleanSupplier connected, boolean issue) {
        String request = UUID.randomUUID().toString();
        long start = System.currentTimeMillis();
        Access access = null;
        try {
            String target =
                    switch (toolName) {
                        case "run_select" ->
                                QueryPlan.target((String) args.get("sql"), (String) args.get("db"));
                        case "describe_table" -> args.get("db") + "." + args.get("table");
                        default -> (String) args.get("dataset_id");
                    };
            access =
                    store.readCatalog(
                            (s, cat) ->
                                    Access.resolve(
                                            s,
                                            cat,
                                            actor,
                                            (String) args.get("serviceId"),
                                            target));
            var resolved = access;
            var result =
                    QueryTask.run(
                            actor.user(),
                            deadlineMs,
                            connected,
                            () -> execute(toolName, args, resolved));
            int count = result.get("rows") instanceof List<?> rows ? rows.size() : 0;
            result.put("request_id", request);
            result.put("trace_id", request);
            if (toolName.equals("run_select") || toolName.equals("query_metrics"))
                result.put("dataset_id", access.release().dataset());
            try {
                require(json.writeValueAsBytes(result).length <= 2_000_000, "RESULT_TOO_LARGE");
            } catch (JsonProcessingException e) {
                throw new Problem(500, "RESULT_ENCODING_FAILED");
            }
            record(
                    actor,
                    toolName,
                    request,
                    start,
                    access,
                    "OK",
                    count,
                    (String) result.get("truncation_reason"));
            if (issue && toolName.equals("run_select")
                    && actor.subject() == null && count == 1 && result.get("data_version") != null
                    && !args.containsKey("cursor") && Boolean.TRUE.equals(result.get("result_complete"))) {
                saveReceipt(request, actor.user(), Map.copyOf(args), digest(result), Auth.now() + 300);
                result.put("sourceRequestId", request);
            }
            return result;
        } catch (Problem e) {
            record(actor, toolName, request, start, access, e.getMessage(), 0, null);
            return Map.of("request_id", request, "error", e.getMessage());
        }
    }

    private void record(
            Auth.Identity actor,
            String toolName,
            String request,
            long start,
            Access a,
            String outcome,
            int rows,
            String truncation) {
        String client =
                store.readCatalog(
                        (s, cat) -> {
                            if (outcome.equals("OK") && a != null) a.recheck(s, cat);
                            if (actor.subject() != null) return "external";
                            var token = s.tokens.get(actor.digest());
                            return token == null ? null : token.client();
                        });
        store.recordAudit(
                new Event(
                        request,
                        start,
                        actor.user(),
                        toolName,
                        a == null ? "" : a.release().service(),
                        a == null ? "" : a.principalId(),
                        a == null ? 0 : a.principal().version(),
                        a == null ? 0 : a.release().version(),
                        outcome,
                        rows,
                        System.currentTimeMillis() - start,
                        client,
                        a == null ? null : a.release().dataset(),
                        truncation));
    }

    private Map<String, Object> execute(String name, Map<String, Object> args, Access a) {
        Release r = a.release();
        var result = new LinkedHashMap<String, Object>();
        String version = a.catalogVersion();
        result.put("serviceId", r.service());
        result.put("catalog_version", version);
        result.put("release_version", r.version());
        result.put("data_version", r.dataVersion());
        result.put("policy_version", a.principal().version());
        var definitions = r.metrics().stream().map(Metric::definition).toList();
        if (args.containsKey("dataset_id")) allowed(r.dataset().equals(args.get("dataset_id")));

        switch (name) {
            case "list_databases" ->
                    result.put(
                            "databases",
                            store.readCatalog(
                                    (s, cat) ->
                                            cat.listGrantedDatabases(
                                                    a.binding(), r.service())));
            case "list_tables" -> {
                int pageNum = args.get("page") instanceof Integer p ? p : 1;
                int pageSize = args.get("page_size") instanceof Integer ps ? Math.min(200, ps) : 100;
                var page =
                        store.readCatalog(
                                (s, cat) ->
                                        cat.listGrantedTables(
                                                a.binding(),
                                                r.service(),
                                                (String) args.get("db"),
                                                (String) args.get("prefix"),
                                                pageNum,
                                                pageSize));
                result.put("tables", page.items());
                result.put("total", page.total());
                result.put("has_more", (long) page.page() * page.pageSize() < page.total());
            }
            case "describe_table" -> {
                allowed(r.table().equals(args.get("table")));
                result.put("columns", r.columns());
                result.put("comments", r.comments());
            }
            case "search_datasets" -> {
                int pageNum = args.get("page") instanceof Integer p ? p : 1;
                int limit = args.get("limit") instanceof Integer l ? Math.min(50, l) : 20;
                String q = (String) args.get("query");
                var page =
                        store.readCatalog(
                                (s, cat) ->
                                        cat.searchVisible(
                                                a.binding(), a.principal(), q, pageNum, limit));
                var matches =
                        page.items().stream()
                                .map(
                                        raw -> {
                                            var asset = a.principal().visible(raw);
                                            var entry = new LinkedHashMap<String, Object>();
                                            entry.put("dataset_id", asset.dataset());
                                            if (asset.effectiveScopeColumn() != null)
                                                entry.put("scope_column", asset.effectiveScopeColumn());
                                            entry.put("column_count", asset.columns().size());
                                            entry.put(
                                                    "metrics",
                                                    asset.metrics().stream()
                                                            .map(Metric::definition)
                                                            .toList());
                                            return entry;
                                        })
                                .toList();
                result.put("datasets", matches);
                result.put("total", page.total());
                result.put("truncated", (long) page.page() * page.pageSize() < page.total());
            }
            case "describe_dataset" -> {
                result.put("dataset_id", r.dataset());
                result.put("columns", r.columns());
                result.put("comments", r.comments());
                result.put("metrics", definitions);
                result.put("allowSelect", a.principal().detail() && a.actor().sql());
                result.put("allowed_dimensions", a.principal().allowedFields(r, a.actor().sql(), true));
                result.put("allowed_filters", a.principal().allowedFields(r, a.actor().sql(), false));
                result.put("isolation_mode", warehouse.isolationMode(a));
                result.put("coverage", "unknown");
            }
            case "query_metrics", "run_select" -> {
                boolean detail = name.equals("run_select");
                if (detail) {
                    if (!a.actor().sql()) throw new Problem(403, "INSUFFICIENT_SCOPE");
                    allowed(a.principal().detail());
                } else {
                    require(
                            version.equals(args.getOrDefault("expected_catalog_version", version)),
                            "CATALOG_CHANGED");
                }
                var plan = detail ? QueryPlan.detail(r, args) : QueryPlan.metrics(a, args);
                result.put("isolation_mode", warehouse.isolationMode(a));
                if (!detail) {
                    var coverage = new LinkedHashMap<String, Object>();
                    for (var metric : plan.metrics())
                        coverage.put(metric.id(), metric.coverage(args.get("period")));
                    result.put(
                            "metric_definitions",
                            plan.metrics().stream().map(Metric::definition).toList());
                    result.put("metric_coverage", coverage);
                }
                var comparisons = (List<?>) args.getOrDefault("comparisons", List.of());
                require(
                        comparisons.size() <= 3
                                && (comparisons.isEmpty() || !args.containsKey("cursor")),
                        "INVALID_COMPARISON");
                var windows = new LinkedHashMap<String, Object>();
                for (Object entry : comparisons) {
                    if (!(entry instanceof Map<?, ?> w)
                            || !w.keySet().equals(Set.of("id", "period"))
                            || !(w.get("id") instanceof String label)
                            || windows.containsKey(label))
                        throw new Problem(400, "INVALID_COMPARISON");
                    var child = new HashMap<>(args);
                    child.remove("comparisons");
                    child.put("period", w.get("period"));
                    windows.put(id(label), execute(name, child, a));
                }
                if (!windows.isEmpty()) result.put("comparisons", windows);
                var page =
                        warehouse.execute(a, Cursor.resume(a, plan, (String) args.get("cursor")));
                var rows = page.rows();
                boolean truncated = rows.size() > plan.limit();
                if (truncated && Boolean.TRUE.equals(args.get("require_complete_result")))
                    throw new Problem(400, "INCOMPLETE_RESULT");
                var visible = truncated ? rows.subList(0, plan.limit()) : rows;
                result.put("rows", visible);
                result.put("result_complete", !truncated);
                result.put("truncated", truncated);
                if (truncated) {
                    result.put(
                            "truncation_reason",
                            plan.explicitLimit() ? "EXPLICIT_LIMIT" : "ROW_LIMIT");
                    if (Cursor.stable(a, plan) && windows.isEmpty())
                        result.put(
                                "next_cursor",
                                Cursor.issue(a, plan, visible.getLast(), page.batch()));
                }
            }
            default -> throw new Problem(400, "UNKNOWN_TOOL");
        }
        return result;
    }
}
