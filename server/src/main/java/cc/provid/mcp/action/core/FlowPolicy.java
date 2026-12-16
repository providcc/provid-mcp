package cc.provid.mcp.action.core;

import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;
import java.util.regex.Pattern;

import static cc.provid.mcp.action.core.Dsl.*;

/** Single active branch, with exclusive switches and terminal compensation handlers. */
public final class FlowPolicy {
    private FlowPolicy() {}

    private static final Pattern IDENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");

    public static boolean effect(String kind) {
        return NodeCatalog.isEffect(kind);
    }

    public static boolean external(String kind) {
        return NodeCatalog.isExternal(kind);
    }

    public static boolean error(String label) {
        return label != null && label.toLowerCase(Locale.ROOT).matches(".*(异常|失败|补偿|error|fail).*");
    }

    public static void validate(JsonNode dsl, String tier) {
        String problem = Dsl.validate(dsl);
        if (problem != null) throw new Problem(422, "INVALID_DSL", problem);
        if (!Set.of("high_risk", "guarded_write", "safe_write").contains(tier)) fail("BAD_RISK_TIER");
        var nodes = Dsl.nodes(dsl);
        if (nodes.size() > 256) fail("FLOW_TOO_LARGE");
        var byId = new HashMap<String, NodeDef>();
        var outgoing = new HashMap<String, List<EdgeDef>>();
        var incoming = new HashSet<String>();
        for (var n : nodes) {
            byId.put(n.id(), n);
            NodeSpec spec = NodeCatalog.find(n.kind()).orElse(null);
            if (spec == null) fail("CONNECTOR_NOT_IMPLEMENTED");
            JsonNode cfg = n.config() == null ? null : n.config();
            if (cfg != null && !cfg.isObject()) fail("INVALID_NODE_CONFIG");
            validateNodeConfig(n.kind(), cfg == null ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : cfg);
        }
        for (var e : edges(dsl)) {
            incoming.add(e.target());
            outgoing.computeIfAbsent(e.source(), k -> new ArrayList<>()).add(e);
            if (error(e.label()) != byId.get(e.target()).kind().equals("compensate"))
                fail("INVALID_HANDLER");
        }
        var roots = nodes.stream().filter(n -> !incoming.contains(n.id())).toList();
        if (roots.size() != 1 || !Set.of("mcp_action", "webhook", "schedule").contains(roots.getFirst().kind()))
            fail("INVALID_ENTRY");
        var seen = new HashSet<State>();
        walk(new State(roots.getFirst().id(), false), tier, byId, outgoing, new HashSet<>(), seen);
        if (seen.stream().map(State::id).distinct().count() != nodes.size()) fail("UNREACHABLE_NODE");
    }

    private static void validateNodeConfig(String kind, JsonNode cfg) {
        switch (kind) {
            case "postgres", "mysql", "doris", "sql_execute" -> {
                String sql = cfg.path("sql").asText("");
                if (sql.isBlank()) fail("BAD_SQL");
                var command = SqlCommand.compile(sql);
                String normalized = command.sql().trim().toLowerCase(Locale.ROOT);
                if (normalized.startsWith("select") || normalized.startsWith("with") || normalized.startsWith("show"))
                    fail("READ_SQL_FORBIDDEN");
                validateExpectedRows(cfg);
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
            }
            case "jdbc_write" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                String table = cfg.path("table").asText("");
                if (!IDENT.matcher(table).matches()) fail("INVALID_TABLE");
                JsonNode columns = cfg.path("columns");
                JsonNode rows = cfg.path("rows");
                if (columns.isObject() && !columns.isEmpty()) {
                    var it = columns.fieldNames();
                    while (it.hasNext()) if (!IDENT.matcher(it.next()).matches()) fail("INVALID_COLUMN");
                } else if (rows.isArray() && !rows.isEmpty()) {
                    if (rows.size() > 500) fail("TOO_MANY_ROWS");
                    for (JsonNode row : rows) {
                        if (!row.isObject() || row.isEmpty()) fail("INVALID_ROWS");
                        var it = row.fieldNames();
                        while (it.hasNext()) if (!IDENT.matcher(it.next()).matches()) fail("INVALID_COLUMN");
                    }
                } else {
                    fail("INVALID_COLUMNS");
                }
                validateExpectedRows(cfg);
            }
            case "jdbc_select_never_exposed" -> {
                fail("READ_SQL_FORBIDDEN");
            }
            case "data_query" -> {
                if (!IDENT.matcher(cfg.path("serviceId").asText("")).matches()) fail("INVALID_RELEASE");
                String sql = cfg.path("sql").asText("");
                if (sql.isBlank() || sql.contains("{{") || sql.contains("}}") || sql.contains(";"))
                    fail("INVALID_QUERY");
                try {
                    QueryPlan.target(sql, cfg.path("db").asText(null));
                } catch (RuntimeException e) {
                    fail("INVALID_QUERY");
                }
            }
            case "http" -> {
                String method = cfg.path("method").asText("POST").toUpperCase(Locale.ROOT);
                if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method)) fail("BAD_METHOD");
                for (String key : List.of("headers", "query", "bodyJson"))
                    if (cfg.has(key) && !cfg.get(key).isObject()) fail("INVALID_NODE_CONFIG");
                if (cfg.has("timeoutMs") && (!cfg.get("timeoutMs").isInt() || cfg.get("timeoutMs").asInt() < 100 || cfg.get("timeoutMs").asInt() > 30000))
                    fail("BAD_TIMEOUT");
            }
            case "soap" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "operation", "INVALID_OPERATION");
            }
            case "im_bot" -> {
                requireTextAny(cfg, List.of("connectionId", "url"), "CONNECTION_REQUIRED");
                if (!Set.of("feishu", "dingtalk", "wecom", "generic").contains(cfg.path("provider").asText("feishu")))
                    fail("BAD_PROVIDER");
            }
            case "email_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "to", "RECIPIENT_REQUIRED");
            }
            case "tcp" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                int timeout = cfg.path("timeoutMs").asInt(3000);
                if (timeout < 100 || timeout > 20000) fail("BAD_TIMEOUT");
                int max = cfg.path("maxResponseBytes").asInt(65536);
                if (max < 1 || max > 1048576) fail("BAD_LIMIT");
            }
            case "sftp_read", "sftp_write", "ftp_read", "ftp_write" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                validateRemotePath(cfg.path("path").asText(""));
                if (kind.endsWith("_write")) {
                    requireTextAny(cfg, List.of("content", "contentBase64"), "CONTENT_REQUIRED");
                } else {
                    int max = cfg.path("maxBytes").asInt(1048576);
                    if (max < 1 || max > 10 * 1024 * 1024) fail("BAD_LIMIT");
                }
            }
            case "file_download", "file_upload" -> {
                requireTextAny(cfg, List.of("connectionId", "url"), "CONNECTION_REQUIRED");
                if (kind.equals("file_upload")) {
                    requireTextAny(cfg, List.of("content", "contentBase64"), "CONTENT_REQUIRED");
                    if (!Set.of("POST", "PUT", "PATCH").contains(cfg.path("method").asText("PUT").toUpperCase(Locale.ROOT)))
                        fail("BAD_METHOD");
                }
                int max = cfg.path("maxBytes").asInt(1048576);
                if (max < 1 || max > 5 * 1024 * 1024) fail("BAD_LIMIT");
            }
            case "kafka_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "topic", "TOPIC_REQUIRED");
            }
            case "rabbitmq_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "routingKey", "ROUTING_KEY_REQUIRED");
            }
            case "rocketmq_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "topic", "TOPIC_REQUIRED");
            }
            case "mqtt_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "topic", "TOPIC_REQUIRED");
                int qos = cfg.path("qos").asInt(1);
                if (qos < 0 || qos > 2) fail("BAD_QOS");
            }
            case "jms_send" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "destination", "DESTINATION_REQUIRED");
                if (!Set.of("queue", "topic").contains(cfg.path("destinationType").asText("queue"))) fail("BAD_DESTINATION_TYPE");
            }
            case "dubbo" -> {
                requireText(cfg, "connectionId", "CONNECTION_REQUIRED");
                requireText(cfg, "interfaceName", "INTERFACE_REQUIRED");
                requireText(cfg, "method", "METHOD_REQUIRED");
            }
            case "async_queue", "async_callback" -> {
                int ttl = cfg.path("timeoutSec").asInt(900);
                if (ttl < 10 || ttl > 86400) fail("BAD_TIMEOUT");
            }
            case "delay" -> {
                if (cfg.has("milliseconds") && !cfg.get("milliseconds").isInt()) fail("BAD_DELAY");
                int ms = cfg.path("milliseconds").asInt(1000);
                if (ms < 0 || ms > 30000) fail("BAD_DELAY");
            }
            case "sub_process" -> requireText(cfg, "flowId", "INVALID_SUBFLOW");
            case "switch" -> {
                if (!cfg.path("expression").isTextual() || cfg.path("expression").asText().isBlank())
                    fail("INVALID_SWITCH");
                if (cfg.path("trueLabel").asText("true").equals(cfg.path("falseLabel").asText("false")))
                    fail("INVALID_SWITCH");
            }
            case "compensate" -> {
                if (cfg.hasNonNull("sql")) {
                    var sql = SqlCommand.compile(cfg.get("sql").asText());
                    if (sql.sql().regionMatches(true, 0, "select", 0, 6)) fail("UNCONFIRMED_COMPENSATION");
                    if (cfg.has("expectedRows") && (!cfg.get("expectedRows").isInt() || cfg.get("expectedRows").asInt() < 1))
                        fail("BAD_ROW_COUNT");
                } else if (!cfg.hasNonNull("bodyJson") || cfg.path("path").asText("").isBlank()
                        || !Set.of("POST", "PUT", "PATCH", "DELETE")
                        .contains(cfg.path("method").asText("POST").toUpperCase(Locale.ROOT))) {
                    fail("UNCONFIRMED_COMPENSATION");
                }
            }
            case "variable_set" -> {
                JsonNode vars = cfg.path("variables");
                if (!vars.isObject()) fail("INVALID_VARIABLES");
                var it = vars.fields();
                while (it.hasNext()) {
                    var e = it.next();
                    if (!e.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) fail("INVALID_VARIABLES");
                    if (e.getValue().isObject()) {
                        String op = e.getValue().path("op").asText("set");
                        if (!Set.of("set", "increment", "append", "merge").contains(op)) fail("INVALID_VARIABLES");
                    }
                }
            }
            case "data_filter" -> {
                if (cfg.path("condition").asText("true").isBlank()) fail("INVALID_FILTER");
                int max = cfg.path("maxItems").asInt(1000);
                if (max < 1 || max > 2000) fail("BAD_LIMIT");
            }
            case "data_merge" -> {
                if (!Set.of("array", "object").contains(cfg.path("mode").asText("array"))) fail("INVALID_MERGE");
                JsonNode sources = cfg.path("sources");
                if (!sources.isArray() || sources.size() > 32) fail("INVALID_MERGE");
                int max = cfg.path("maxItems").asInt(1000);
                if (max < 1 || max > 2000) fail("BAD_LIMIT");
            }
            case "data_split" -> {
                int size = cfg.path("chunkSize").asInt(100);
                if (size < 1 || size > 500) fail("BAD_CHUNK_SIZE");
                int max = cfg.path("maxItems").asInt(2000);
                if (max < 1 || max > 2000) fail("BAD_LIMIT");
            }
            case "response_crop" -> {
                int max = cfg.path("maxStringLength").asInt(0);
                if (max < 0 || max > 10000) fail("BAD_LIMIT");
            }
            default -> {
                // Node-specific flexible config is validated at runtime; schema is exposed to the console.
            }
        }
    }

    private static void validateExpectedRows(JsonNode cfg) {
        if (cfg.has("expectedRows") && (!cfg.get("expectedRows").isInt() || cfg.get("expectedRows").asInt() < 1))
            fail("BAD_ROW_COUNT");
    }

    private static void requireText(JsonNode cfg, String field, String code) {
        if (cfg.path(field).asText("").isBlank()) fail(code);
    }

    private static void requireTextAny(JsonNode cfg, List<String> fields, String code) {
        for (String f : fields) if (!cfg.path(f).asText("").isBlank()) return;
        fail(code);
    }

    private static void validateRemotePath(String path) {
        if (path == null || path.isBlank() || path.length() > 1024 || path.indexOf('\0') >= 0
                || path.contains("..") || path.startsWith("~"))
            fail("INVALID_REMOTE_PATH");
    }

    private record State(String id, boolean approved) {}

    private static void walk(State state, String tier, Map<String, NodeDef> nodes,
                             Map<String, List<EdgeDef>> edges, Set<String> active, Set<State> seen) {
        if (!active.add(state.id())) fail("CYCLIC_FLOW");
        if (seen.add(state)) {
            var node = nodes.get(state.id());
            boolean approved = state.approved() || node.kind().equals("approval");
            var out = edges.getOrDefault(state.id(), List.of());
            if ("high_risk".equals(tier) && !approved && (effect(node.kind()) || out.isEmpty()))
                fail("APPROVAL_REQUIRED");
            if (node.kind().equals("compensate") && !out.isEmpty()) fail("INVALID_HANDLER");
            if (node.kind().equals("switch")) {
                if (node.config() == null || out.size() != 2) fail("INVALID_SWITCH");
                var yes = node.config().path("trueLabel").asText("true");
                var no = node.config().path("falseLabel").asText("false");
                var labels = out.stream().map(EdgeDef::label).toList();
                if (!labels.contains(yes) || !labels.contains(no)) fail("INVALID_SWITCH");
            } else if (out.stream().filter(e -> !error(e.label())).count() > 1) fail("PARALLEL_FLOW_UNSUPPORTED");
            for (var e : out) walk(new State(e.target(), approved), tier, nodes, edges, active, seen);
        }
        active.remove(state.id());
    }

    private static void fail(String code) {
        throw new Problem(422, code);
    }
}
