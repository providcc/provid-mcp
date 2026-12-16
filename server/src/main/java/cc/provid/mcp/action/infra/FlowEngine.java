package cc.provid.mcp.action.infra;

import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.action.core.FlowPolicy;
import cc.provid.mcp.action.core.SqlCommand;
import cc.provid.mcp.action.core.Dsl;
import cc.provid.mcp.action.core.Dsl.EdgeDef;
import cc.provid.mcp.action.core.Dsl.NodeDef;
import cc.provid.mcp.action.core.ExprEvaluator;
import cc.provid.mcp.action.core.InputValidator;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.action.infra.ConnectionRepository.ConnectionRecord;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Deterministic DAG execution engine with Dry-Run, approval pause/resume and Saga compensation. */
@Component
public class FlowEngine {
    private final ConnectionRepository connections;
    private final ObjectMapper json;
    private static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    public interface Effects {
        void before(String nodeId);
        void confirmed(String nodeId);
        String operation();
    }

    private final Map<String, ConnectionRecord> pinned;
    private final Effects effects;
    @org.springframework.beans.factory.annotation.Autowired
    public FlowEngine(ConnectionRepository connections, ObjectMapper json) {
        this(connections, json, null, null);
    }

    private FlowEngine(ConnectionRepository connections, ObjectMapper json, Map<String, ConnectionRecord> pinned, Effects effects) {
        this.pinned = pinned;
        this.effects = effects;
        this.connections = connections;
        this.json = json;
    }

    public Map<String, ConnectionRecord> snapshot(JsonNode dsl) {
        var result = new java.util.TreeMap<String, ConnectionRecord>();
        for (var n : Dsl.nodes(dsl)) {
            if (!FlowPolicy.effect(n.kind())) continue;
            var cfg = n.config()==null ? json.createObjectNode() : n.config();
            String url = cfg.path("url").asText("");
            if (!url.isBlank()) {
                if (url.contains("{{")) throw new Problem(422,"STATIC_URL_REQUIRED");
                try {
                    var uri = URI.create(url);
                    if (uri.getHost()==null || uri.getUserInfo()!=null || !Set.of("http","https").contains(uri.getScheme()))
                        throw new Problem(422,"BAD_ENDPOINT");
                } catch (IllegalArgumentException ex) {
                    throw new Problem(422,"BAD_ENDPOINT");
                }
            }
            String id = cfg.path("connectionId").asText("");
            if (!id.isBlank()) {
                var conn = result.computeIfAbsent(id, connections::require);
                if ("compensate".equals(n.kind())) {
                    boolean matching = cfg.has("sql") ? Set.of("postgres","mysql","doris").contains(conn.kind())
                            : "http".equals(conn.kind());
                    if (!matching) throw new Problem(422,"INVALID_COMPENSATION_CONNECTION");
                }
            } else if (!(Set.of("http","im_bot").contains(n.kind()) && !cfg.path("url").asText("").isBlank()))
                throw new Problem(422,"CONNECTION_REQUIRED");
        }
        return result;
    }

    public FlowEngine scoped(Map<String, ConnectionRecord> snapshot, Effects log) {
        return new FlowEngine(connections, json, Map.copyOf(snapshot), log);
    }

    private ConnectionRecord connection(String id) {
        if (pinned == null) return connections.require(id);
        if (!pinned.containsKey(id)) throw new Problem(409,"CONNECTION_CHANGED");
        return pinned.get(id);
    }

    public record Step(String nodeId, String nodeName, String category, String status, long durationMs, Object output, String error) {}

    public record PendingApproval(
            String nodeId,
            String nodeLabel,
            String summary,
            String targetSystem,
            String riskTier,
            Map<String, Object> dryRunDiff) {}

    public record RunResult(
            String status,
            Object output,
            List<Step> steps,
            String error,
            PendingApproval pending,
            String pendingNodeId,
            long durationMs) {}

    public RunResult run(JsonNode dsl, Map<String, Object> input, boolean dryRun, String riskTier) {
        FlowPolicy.validate(dsl,riskTier);
        return execute(dsl, input, dryRun, riskTier, new ArrayList<>(), new LinkedHashMap<>(), null, null, new HashSet<>());
    }

    public RunResult resume(JsonNode dsl, Map<String, Object> input, List<Step> priorSteps,
                            String approvedNodeId, Map<String, Object> approvalOutput,
                            boolean dryRun, String riskTier) {
        FlowPolicy.validate(dsl,riskTier);
        List<Step> steps = new ArrayList<>(priorSteps == null ? List.of() : priorSteps);
        LinkedHashMap<String, Object> stepOutputs = new LinkedHashMap<>();
        Set<String> executed = new HashSet<>();
        for (Step s : steps) {
            stepOutputs.put(s.nodeId(), wrap(s.output()));
            executed.add(s.nodeId());
        }
        NodeDef approvalNode = Dsl.nodes(dsl).stream()
                .filter(n -> n.id().equals(approvedNodeId)).findFirst().orElse(null);
        if (approvalNode == null || !"approval".equals(approvalNode.kind()) || !"approved".equals(approvalOutput.get("decision")))
            throw new Problem(409,"INVALID_APPROVAL");
        steps.add(new Step(approvedNodeId, approvalNode == null ? approvedNodeId : approvalNode.label(),
                "control", "success", 0, approvalOutput, null));
        stepOutputs.put(approvedNodeId, wrap(approvalOutput));
        executed.add(approvedNodeId);

        Deque<String> queue = new ArrayDeque<>();
        for (EdgeDef e : Dsl.edges(dsl)) {
            if (e.source().equals(approvedNodeId) && !isErrorLabel(e.label())) queue.add(e.target());
        }
        return execute(dsl, input, dryRun, riskTier, steps, stepOutputs, queue, System.currentTimeMillis(), executed);
    }

    private RunResult execute(
            JsonNode dsl,
            Map<String, Object> input,
            boolean dryRun,
            String riskTier,
            List<Step> steps,
            Map<String, Object> stepOutputs,
            Deque<String> initialQueue,
            Long startMsArg,
            Set<String> executed) {
        List<NodeDef> nodes = Dsl.nodes(dsl);
        Map<String, NodeDef> byId = new LinkedHashMap<>();
        for (NodeDef n : nodes) byId.put(n.id(), n);
        List<EdgeDef> edges = Dsl.edges(dsl);

        Deque<String> queue = initialQueue;
        if (queue == null) {
            Set<String> incoming = new HashSet<>();
            for (EdgeDef e : edges) incoming.add(e.target());
            queue = new ArrayDeque<>();
            for (NodeDef n : nodes) if (!incoming.contains(n.id())) queue.add(n.id());
            if (queue.isEmpty() && !nodes.isEmpty()) queue.add(nodes.get(0).id());
        }
        long startMs = startMsArg == null ? System.currentTimeMillis() : startMsArg;
        Object lastOutput = null;
        if (!steps.isEmpty()) lastOutput = steps.get(steps.size() - 1).output();

        while (!queue.isEmpty()) {
            String nodeId = queue.poll();
            if (!executed.add(nodeId)) continue;
            NodeDef node = byId.get(nodeId);
            if (node == null) continue;

            Map<String, Object> root = new LinkedHashMap<>();
            root.put("input", input);
            root.put("steps", stepOutputs);

            if ("approval".equals(node.kind())) {
                JsonNode cfg = node.config() == null ? json.createObjectNode() : node.config();
                String msgTemplate = cfg.path("message").asText("");
                Object resolvedMessage = msgTemplate.isBlank()
                        ? node.label()
                        : ExprEvaluator.resolveTemplate(msgTemplate, root);
                String targetSystem = "";
                Map<String, Object> diff = new LinkedHashMap<>();
                for (EdgeDef e : edges) {
                    if (!e.source().equals(nodeId) || isErrorLabel(e.label())) continue;
                    NodeDef next = byId.get(e.target());
                    if (next == null) continue;
                    targetSystem = describeTarget(next);
                    Map<String, Object> planned = new LinkedHashMap<>();
                    planned.put("node", next.label());
                    planned.put("kind", next.kind());
                    if (next.config() != null) {
                        for (String key : List.of("method", "path", "connectionId", "sql", "functionName", "table", "operation")) {
                            if (next.config().hasNonNull(key)) planned.put(key, next.config().get(key).asText());
                        }
                    }
                    diff.put("plannedAction", planned);
                    break;
                }
                diff.put("approvalNode", node.label());
                diff.put("input", input);
                diff.put("upstream", lastOutput);
                PendingApproval pending = new PendingApproval(
                        nodeId, node.label(), String.valueOf(resolvedMessage),
                        targetSystem.isBlank() ? "待确认的下游系统" : targetSystem,
                        riskTier, diff);
                return new RunResult("WAITING_APPROVAL", lastOutput, steps, null, pending, nodeId,
                        System.currentTimeMillis() - startMs);
            }

            long nodeStart = System.currentTimeMillis();
            try {
                if ("switch".equals(node.kind())) {
                    JsonNode cfg = node.config() == null ? json.createObjectNode() : node.config();
                    boolean matched = ExprEvaluator.evalBool(cfg.path("expression").asText("false"), root);
                    String trueLabel = cfg.path("trueLabel").asText("true");
                    String falseLabel = cfg.path("falseLabel").asText("false");
                    String chosen = matched ? trueLabel : falseLabel;
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("matched", matched);
                    out.put("branch", chosen);
                    steps.add(new Step(nodeId, node.label(), node.category(), "success",
                            System.currentTimeMillis() - nodeStart, out, null));
                    stepOutputs.put(nodeId, wrap(out));
                    lastOutput = out;
                    List<EdgeDef> outgoing = edges.stream().filter(e -> e.source().equals(nodeId)).toList();
                    List<EdgeDef> chosenEdges = outgoing.stream()
                            .filter(e -> e.label() != null && e.label().equals(chosen)).toList();
                    if (chosenEdges.isEmpty()) {
                        chosenEdges = outgoing.stream().filter(e -> e.label() == null).toList();
                    }
                    for (EdgeDef e : chosenEdges) queue.add(e.target());
                    continue;
                }

                if (FlowPolicy.effect(node.kind()) && "high_risk".equals(riskTier) && initialQueue == null)
                    throw new Problem(403,"APPROVAL_REQUIRED");
                Object output = guardedNode(node,root,input,dryRun,stepOutputs);
                long dur = System.currentTimeMillis() - nodeStart;
                steps.add(new Step(nodeId, node.label(), node.category(), "success", dur, output, null));
                stepOutputs.put(nodeId, wrap(output));
                lastOutput = output;
                for (EdgeDef e : edges) {
                    if (e.source().equals(nodeId) && !isErrorLabel(e.label())) queue.add(e.target());
                }
            } catch (Exception ex) {
                String error = errorMessage(ex);
                long dur = System.currentTimeMillis() - nodeStart;
                steps.add(new Step(nodeId, node.label(), node.category(), "failed", dur, null, error));
                List<EdgeDef> errEdges = edges.stream()
                        .filter(e -> e.source().equals(nodeId) && isErrorLabel(e.label())).toList();
                // A failed policy check or unknown network outcome cannot authorize another write.
                if (ex instanceof java.io.IOException || ex instanceof InterruptedException || ex instanceof java.sql.SQLException
                        || (ex instanceof Problem p && (p.status()==403 || p.status()==409 || p.status()>=500)))
                    errEdges = List.of();
                if (!errEdges.isEmpty()) {
                    boolean allOk = true;
                    Object compOutput = null;
                    for (EdgeDef e : errEdges) {
                        NodeDef cnode = byId.get(e.target());
                        if (cnode == null) continue;
                        long cs = System.currentTimeMillis();
                        try {
                            if (dryRun || !"compensate".equals(cnode.kind()))
                                throw new Problem(409,"UNCONFIRMED_COMPENSATION");
                            Object co = guardedNode(cnode,root,input,false,stepOutputs);
                            steps.add(new Step(cnode.id(), cnode.label(), cnode.category(), "success",
                                    System.currentTimeMillis() - cs, co, null));
                            stepOutputs.put(cnode.id(), wrap(co));
                            compOutput = co;
                        } catch (Exception ce) {
                            allOk = false;
                            steps.add(new Step(cnode.id(), cnode.label(), cnode.category(), "failed",
                                    System.currentTimeMillis() - cs, null, errorMessage(ce)));
                        }
                    }
                    return new RunResult(allOk ? "COMPENSATED" : "FAILED", compOutput, steps, error,
                            null, null, System.currentTimeMillis() - startMs);
                }
                return new RunResult("FAILED", null, steps, error, null, null,
                        System.currentTimeMillis() - startMs);
            }
        }
        return new RunResult("SUCCESS", lastOutput, steps, null, null, null,
                System.currentTimeMillis() - startMs);
    }

    private Object guardedNode(NodeDef node, Map<String,Object> root, Object input, boolean dryRun,
                               Map<String,Object> outputs) throws Exception {
        if (dryRun || !FlowPolicy.effect(node.kind())) return executeNode(node,root,input,dryRun,outputs);
        if (effects == null) throw new Problem(409,"EXECUTION_CONTEXT_REQUIRED");
        effects.before(node.id());
        root.put("operationId", Crypto.sha256Hex(effects.operation() + "/" + node.id()));
        Object result = executeNode(node,root,input,false,outputs);
        effects.confirmed(node.id());
        return result;
    }

    private Object executeNode(NodeDef node, Map<String, Object> root, Object rawInput,
                               boolean dryRun, Map<String, Object> stepOutputs) throws Exception {
        JsonNode cfg = node.config() == null ? json.createObjectNode() : node.config();
        @SuppressWarnings("unchecked")
        Map<String, Object> inputMap = rawInput instanceof Map<?, ?> m
                ? (Map<String, Object>) m : new LinkedHashMap<>();

        return switch (node.kind()) {
            case "mcp_action", "webhook", "schedule" -> {
                Map<String, Object> out = new LinkedHashMap<>(inputMap);
                if ("schedule".equals(node.kind())) out.put("scheduledAt", Instant.now().toString());
                yield out;
            }
            case "mapping" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                JsonNode mappings = cfg.path("mappings");
                if (mappings.isObject()) {
                    mappings.fields().forEachRemaining(e -> {
                        Object template = json.convertValue(e.getValue(), Object.class);
                        out.put(e.getKey(), ExprEvaluator.resolveTemplate(template, root));
                    });
                    yield out;
                }
                if (cfg.hasNonNull("expression")) {
                    out.put("result", ExprEvaluator.evaluate(cfg.get("expression").asText(), root));
                    yield out;
                }
                yield out;
            }
            case "schema_validate" -> {
                JsonNode schema = cfg.path("schema").isObject() ? cfg.path("schema") : cfg;
                List<Map<String, String>> errors = InputValidator.validate(schema, inputMap);
                if (!errors.isEmpty()) {
                    throw new Problem(422, "VALIDATION_FAILED", formatErrors(errors));
                }
                yield Map.of("valid", true);
            }
            case "xml_json" -> {
                String mode = cfg.path("mode").asText("json_to_xml");
                if ("xml_to_json".equals(mode)) {
                    String xml = cfg.path("xml").asText("");
                    if (xml.isBlank()) {
                        Object candidate = stepOutputs.values().stream().findFirst().orElse(null);
                        xml = String.valueOf(candidate);
                    }
                    yield xmlToJson(xml);
                }
                String rootTag = cfg.path("rootTag").asText("data");
                yield Map.of("xml", jsonToXml(rootTag, inputMap));
            }
            case "script" -> {
                Object value = ExprEvaluator.evaluate(cfg.path("expression").asText("null"), root);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("result", value);
                yield out;
            }
            case "loop" -> {
                String itemsPath = cfg.path("items").asText("");
                int count = 0;
                if (!itemsPath.isBlank()) {
                    Object items = ExprEvaluator.readPath(root, itemsPath);
                    if (items instanceof List<?> list) count = list.size();
                }
                yield Map.of("iterations", count, "passthrough", true);
            }
            case "http" -> handleHttp(node, cfg, root, dryRun);
            case "soap" -> handleSoap(node, cfg, root, inputMap, dryRun);
            case "im_bot" -> handleImBot(node, cfg, root, dryRun);
            case "postgres", "mysql", "oracle", "mssql", "doris" -> handleJdbc(node, cfg, root, dryRun);
            case "sap_rfc" -> {
                if (dryRun) yield dryRunSkip("sap_rfc", node);
                throw new Problem(501, "CONNECTOR_NOT_IMPLEMENTED",
                        "SAP RFC 连接器需要安装扩展模块（SAP JCo），当前主构建不包含商业驱动");
            }
            case "sftp" -> {
                if (dryRun) yield dryRunSkip("sftp", node);
                throw new Problem(501, "CONNECTOR_NOT_IMPLEMENTED", "SFTP 连接器将在后续版本提供");
            }
            case "compensate" -> handleCompensate(node, cfg, root, dryRun);
            default -> throw new Problem(400, "UNKNOWN_NODE_KIND", "未知节点类型: " + node.kind());
        };
    }

    private Map<String, Object> handleHttp(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        String method = cfg.path("method").asText("POST").toUpperCase();
        String rawPath = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("path").asText(""), root));
        String rawUrl = cfg.hasNonNull("url") ? String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("url").asText(), root)) : "";
        String url;
        ConnectionRecord conn = null;
        if (!rawUrl.isBlank()) {
            url = rawUrl;
        } else {
            conn = connection(cfg.path("connectionId").asText(""));
            url = joinUrl(conn.endpoint(), rawPath);
        }
        if (dryRun) {
            Map<String, Object> out = dryRunSkip("http", node);
            out.put("method", method);
            out.put("url", url);
            return out;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        JsonNode h = cfg.path("headers");
        if (h.isObject()) {
            h.fields().forEachRemaining(e -> headers.put(e.getKey(),
                    String.valueOf(ExprEvaluator.resolveTemplate(e.getValue().asText(), root))));
        }
        Object body = null;
        if (cfg.has("bodyJson")) {
            Object raw = json.convertValue(cfg.get("bodyJson"), Object.class);
            body = ExprEvaluator.resolveTemplate(raw, root);
        } else if (cfg.hasNonNull("bodyText")) {
            body = ExprEvaluator.resolveTemplate(cfg.get("bodyText").asText(), root);
        }
        return httpCall(root,method, url, headers, body, "application/json");
    }

    private Map<String, Object> handleSoap(NodeDef node, JsonNode cfg, Map<String, Object> root,
                                           Map<String, Object> input, boolean dryRun) throws Exception {
        if (dryRun) {
            Map<String, Object> out = dryRunSkip("soap", node);
            out.put("operation", cfg.path("operation").asText("invoke"));
            return out;
        }
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        String operation = cfg.path("operation").asText("invoke");
        String envelope;
        if (cfg.hasNonNull("envelopeTemplate")) {
            envelope = String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("envelopeTemplate").asText(), root));
        } else {
            envelope = "<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                    + "<soapenv:Header/><soapenv:Body><" + XML_TAG(operation) + ">"
                    + innerXml(input) + "</" + XML_TAG(operation) + "></soapenv:Body></soapenv:Envelope>";
        }
        return httpCall(root,"POST", conn.endpoint(), Map.of(), envelope, "text/xml; charset=utf-8");
    }

    private Map<String, Object> handleImBot(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("im_bot", node);
        String url = cfg.path("url").asText("");
        if (url.isBlank()) {
            ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
            url = conn.endpoint();
        }
        Object msgResolved = ExprEvaluator.resolveTemplate(cfg.path("message").asText("业务写入通知"), root);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msg_type", "text");
        payload.put("content", Map.of("text", String.valueOf(msgResolved)));
        return httpCall(root,"POST", url, Map.of(), payload, "application/json");
    }

    private Map<String, Object> handleJdbc(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        var command = SqlCommand.compile(cfg.path("sql").asText(""));
        if (dryRun) return dryRunSkip(node.kind(),node);
        var conn = connection(cfg.path("connectionId").asText(""));
        return jdbcExecute(node.kind(),conn,command,root,cfg.path("expectedRows").asInt(1));
    }

    private Map<String,Object> jdbcExecute(String kind, ConnectionRecord conn, SqlCommand command,
                                           Map<String,Object> root, int expectedRows) throws Exception {
        String jdbcUrl = jdbcUrl(kind, conn.endpoint());
        Properties props = new Properties();
        String username = conn.config().get("username") == null ? null : String.valueOf(conn.config().get("username"));
        String password = conn.config().get("password") == null ? null : String.valueOf(conn.config().get("password"));
        if (username == null || password == null) {
            try {
                URI uri = URI.create(conn.endpoint());
                if (uri.getUserInfo() != null) {
                    String[] parts = uri.getUserInfo().split(":", 2);
                    if (username == null) username = parts[0];
                    if (password == null && parts.length > 1) password = parts[1];
                }
            } catch (Exception ignored) {
                // ignore malformed userinfo
            }
        }
        if (username != null) props.setProperty("user", username);
        if (password != null) props.setProperty("password", password);
        if (expectedRows < 1) throw new Problem(422,"BAD_ROW_COUNT");
        props.setProperty("connectTimeout", "postgres".equals(kind) ? "6" : "6000");
        try (Connection c = DriverManager.getConnection(jdbcUrl,props);
             var st = c.prepareStatement(command.sql())) {
            st.setQueryTimeout(12);
            command.bind(st,root);
            if (command.sql().toLowerCase(java.util.Locale.ROOT).startsWith("select")) {
                st.setMaxRows(501);
                List<Map<String,Object>> rows = new ArrayList<>();
                try (ResultSet rs = st.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    while (rs.next()) {
                        if (rows.size()>=500) throw new Problem(422,"RESULT_TOO_LARGE");
                        var row = new LinkedHashMap<String,Object>();
                        for (int i=1;i<=meta.getColumnCount();i++) row.put(meta.getColumnLabel(i),rs.getObject(i));
                        rows.add(row);
                    }
                }
                return Map.of("rowCount",rows.size(),"rows",rows);
            }
            c.setAutoCommit(false);
            try {
                int changed=st.executeUpdate();
                if (changed!=expectedRows) throw new Problem(409,"AFFECTED_ROWS_MISMATCH");
                c.commit();
                return Map.of("affectedRows",changed);
            } catch (Exception ex) {
                c.rollback();
                throw ex;
            }
        }
    }

    private Map<String, Object> handleCompensate(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) {
            Map<String, Object> out = dryRunSkip("compensate", node);
            out.put("compensated", false);
            return out;
        }
        if (cfg.hasNonNull("sql")) {
            var conn = connection(cfg.path("connectionId").asText(""));
            var command = SqlCommand.compile(cfg.get("sql").asText());
            if (command.sql().toLowerCase(java.util.Locale.ROOT).startsWith("select"))
                throw new Problem(422,"UNCONFIRMED_COMPENSATION");
            return jdbcExecute(conn.kind(),conn,command,root,cfg.path("expectedRows").asInt(1));
        }
        String cid = cfg.path("connectionId").asText("");
        if (!cid.isBlank()) {
            ConnectionRecord conn = connection(cid);
            if ("http".equals(conn.kind()) && cfg.has("bodyJson") && cfg.hasNonNull("path")) {
                String method = cfg.path("method").asText("POST").toUpperCase();
                String path = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("path").asText(""), root));
                String url = joinUrl(conn.endpoint(), path);
                Object body = cfg.has("bodyJson")
                        ? ExprEvaluator.resolveTemplate(json.convertValue(cfg.get("bodyJson"), Object.class), root)
                        : Map.of("note", cfg.path("note").asText("补偿执行"));
                return httpCall(root,method, url, Map.of(), body, "application/json");
            }
        }
        throw new Problem(409,"UNCONFIRMED_COMPENSATION");
    }

    private Map<String, Object> httpCall(Map<String,Object> root, String method, String url, Map<String, String> headers,
                                         Object body, String contentType) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12));
        for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
        b.setHeader("Idempotency-Key", (String)root.get("operationId"));
        if (body != null) {
            String payload = body instanceof String s ? s : json.writeValueAsString(body);
            if (contentType != null && !contentType.isBlank()) b.header("Content-Type", contentType);
            b.method(method, HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        // An asynchronous acknowledgement is not a final business receipt.
        if (resp.statusCode() == 202) throw new Problem(409, "DOWNSTREAM_PENDING");
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new Problem(502, "HTTP_ERROR", "HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 300));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", resp.statusCode());
        Object parsed = parseBody(resp.body());
        if (parsed instanceof Map<?,?> bodyMap
                && (Boolean.FALSE.equals(bodyMap.get("success")) || Boolean.FALSE.equals(bodyMap.get("ok"))))
            throw new Problem(409, "DOWNSTREAM_REJECTED");
        out.put("body", parsed);
        return out;
    }

    private Object parseBody(String body) {
        if (body == null || body.isBlank()) return "";
        String trimmed = body.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                return json.readValue(trimmed, Object.class);
            } catch (Exception ignored) {
                return body;
            }
        }
        return body;
    }

    private static Map<String, Object> dryRunSkip(String kind, NodeDef node) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", true);
        out.put("skipped", true);
        out.put("kind", kind);
        out.put("node", node.label());
        out.put("note", "外部系统调用已在 Dry-Run 预演中跳过");
        return out;
    }

    private static Map<String, Object> wrap(Object output) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("output", output);
        return m;
    }

    private static boolean isErrorLabel(String label) {
        return FlowPolicy.error(label);
    }

    private static String describeTarget(NodeDef next) {
        String target = next.label() + " (" + next.kind() + ")";
        if (next.config() != null) {
            for (String key : List.of("connectionId", "functionName", "operation", "path", "table")) {
                if (next.config().hasNonNull(key) && !next.config().get(key).asText().isBlank()) {
                    target += " · " + key + "=" + next.config().get(key).asText();
                    break;
                }
            }
        }
        return target;
    }

    private static String errorMessage(Exception ex) {
        if (ex instanceof Problem p) return p.getMessage();
        return ex.getMessage() == null || ex.getMessage().isBlank() ? ex.getClass().getSimpleName() : ex.getMessage();
    }

    private static String formatErrors(List<Map<String, String>> errors) {
        List<String> parts = new ArrayList<>();
        for (Map<String, String> e : errors) parts.add(e.get("field") + ": " + e.get("message"));
        return String.join("; ", parts);
    }

    private static String joinUrl(String base, String path) {
        if (path == null || path.isBlank()) return base;
        if (path.startsWith("//") || URI.create(path).isAbsolute()) throw new Problem(422,"RELATIVE_PATH_REQUIRED");
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return b + (path.startsWith("/") ? path : "/" + path);
    }

    private static String jdbcUrl(String kind, String endpoint) {
        if (endpoint == null || endpoint.isBlank()) throw new Problem(400, "BAD_ENDPOINT", "连接地址为空");
        if (endpoint.startsWith("jdbc:")) return endpoint;
        URI uri = URI.create(endpoint);
        String host = uri.getHost() == null ? "localhost" : uri.getHost();
        int port = uri.getPort();
        String db = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        return switch (kind) {
            case "postgres" -> "jdbc:postgresql://" + host + ":" + (port > 0 ? port : 5432) + "/" + db;
            case "doris", "mysql", "mariadb" -> "jdbc:mariadb://" + host + ":" + (port > 0 ? port : ("doris".equals(kind) ? 9030 : 3306)) + "/" + db;
            default -> throw new Problem(501, "CONNECTOR_NOT_IMPLEMENTED", "JDBC 类型暂不支持: " + kind);
        };
    }

    public static String jsonToXml(String rootTag, Object data) {
        StringBuilder sb = new StringBuilder();
        appendXml(sb, safeTag(rootTag), data);
        return sb.toString();
    }

    private static void appendXml(StringBuilder sb, String tag, Object value) {
        sb.append('<').append(tag).append('>');
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                appendXml(sb, safeTag(String.valueOf(e.getKey())), e.getValue());
            }
        } else if (value instanceof List<?> list) {
            for (Object item : list) appendXml(sb, "item", item);
        } else {
            sb.append(escapeXml(value == null ? "" : String.valueOf(value)));
        }
        sb.append("</").append(tag).append('>');
    }

    private static String innerXml(Map<String, Object> data) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : data.entrySet()) {
            appendXml(sb, safeTag(e.getKey()), e.getValue());
        }
        return sb.toString();
    }

    private static String safeTag(String tag) {
        if (tag == null || tag.isBlank()) return "field";
        String cleaned = tag.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (!Character.isLetter(cleaned.charAt(0)) && cleaned.charAt(0) != '_') cleaned = "f_" + cleaned;
        return cleaned;
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    public static Object xmlToJson(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Element root = doc.getDocumentElement();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(root.getTagName(), elementValue(root));
        return out;
    }

    private static Object elementValue(Element el) {
        List<Element> children = new ArrayList<>();
        NodeList list = el.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n instanceof Element e) children.add(e);
        }
        if (children.isEmpty()) return el.getTextContent().trim();
        Map<String, Object> map = new LinkedHashMap<>();
        for (Element c : children) {
            Object value = elementValue(c);
            if (map.containsKey(c.getTagName())) {
                Object existing = map.get(c.getTagName());
                List<Object> arr;
                if (existing instanceof List<?> l) {
                    arr = new ArrayList<>(l);
                } else {
                    arr = new ArrayList<>();
                    arr.add(existing);
                }
                arr.add(value);
                map.put(c.getTagName(), arr);
            } else {
                map.put(c.getTagName(), value);
            }
        }
        return map;
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static String XML_TAG(String raw) {
        return safeTag(raw);
    }
}
