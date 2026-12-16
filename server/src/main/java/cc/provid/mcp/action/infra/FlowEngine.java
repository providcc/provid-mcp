package cc.provid.mcp.action.infra;

import cc.provid.mcp.action.application.DataQueryGateway;
import cc.provid.mcp.action.application.SubflowResolver;
import cc.provid.mcp.action.core.ConnectorPlugin;
import cc.provid.mcp.action.core.Dsl;
import cc.provid.mcp.action.core.Dsl.EdgeDef;
import cc.provid.mcp.action.core.Dsl.NodeDef;
import cc.provid.mcp.action.core.ExprEvaluator;
import cc.provid.mcp.action.core.FlowPolicy;
import cc.provid.mcp.action.core.InputValidator;
import cc.provid.mcp.action.core.NodeCatalog;
import cc.provid.mcp.action.core.SqlCommand;
import cc.provid.mcp.action.infra.ConnectionRepository.ConnectionRecord;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import jakarta.mail.Authenticator;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSContext;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.naming.InitialContext;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Deterministic single-branch execution engine with Dry-Run, approval wait, durable callback wait and Saga compensation. */
@Component
public class FlowEngine {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private static final int MAX_SUBFLOW_DEPTH = 2;
    private static final int MAX_REMOTE_BYTES = 10 * 1024 * 1024;

    private final ConnectionRepository connections;
    private final ObjectMapper json;
    private final DataQueryGateway dataQuery;
    private final SubflowResolver subflows;
    private final ConnectorPluginRegistry plugins;
    private final Map<String, ConnectionRecord> pinned;
    private final Effects effects;
    private final String subject;
    private final int subflowDepth;

    public interface Effects {
        void before(String nodeId);

        void confirmed(String nodeId);

        String operation();

        default WaitTicket wait(String nodeId, String kind, int ttlSec) {
            throw new Problem(409, "WAIT_UNSUPPORTED", "当前执行上下文不支持异步等待");
        }
    }

    public record WaitTicket(String token, long expiresAt, String callbackPath) {}

    @Autowired
    public FlowEngine(ConnectionRepository connections, ObjectMapper json,
                      DataQueryGateway dataQuery, SubflowResolver subflows,
                      ConnectorPluginRegistry plugins) {
        this(connections, json, dataQuery, subflows, plugins, null, null, null, 0);
    }

    public FlowEngine(ConnectionRepository connections, ObjectMapper json) {
        this(connections, json, null, null, new ConnectorPluginRegistry(), null, null, null, 0);
    }

    private FlowEngine(ConnectionRepository connections, ObjectMapper json, DataQueryGateway dataQuery,
                       SubflowResolver subflows, ConnectorPluginRegistry plugins,
                       Map<String, ConnectionRecord> pinned, Effects effects, String subject, int subflowDepth) {
        this.connections = connections;
        this.json = json;
        this.dataQuery = dataQuery;
        this.subflows = subflows;
        this.plugins = plugins;
        this.pinned = pinned;
        this.effects = effects;
        this.subject = subject;
        this.subflowDepth = subflowDepth;
    }

    public Map<String, ConnectionRecord> snapshot(JsonNode dsl) {
        var result = new java.util.TreeMap<String, ConnectionRecord>();
        for (var n : Dsl.nodes(dsl)) {
            NodeSpecResult meta = spec(n.kind());
            if (meta == null || !meta.external()) continue;
            if ("sub_process".equals(n.kind())) continue;
            var cfg = n.config() == null ? json.createObjectNode() : n.config();
            String rawUrl = cfg.path("url").asText("");
            if (!rawUrl.isBlank()) {
                if (rawUrl.contains("{{")) throw new Problem(422, "STATIC_URL_REQUIRED");
                validateStaticHttpUrl(rawUrl);
            }
            String id = cfg.path("connectionId").asText("");
            if (!id.isBlank()) {
                var conn = result.computeIfAbsent(id, connections::require);
                checkConnectionKind(n.kind(), conn);
                if ("compensate".equals(n.kind())) {
                    boolean sql = cfg.has("sql");
                    if (sql && !Set.of("postgres", "mysql", "doris").contains(conn.kind()))
                        throw new Problem(422, "INVALID_COMPENSATION_CONNECTION");
                    if (!sql && !Set.of("http", "webhook").contains(conn.kind()))
                        throw new Problem(422, "INVALID_COMPENSATION_CONNECTION");
                }
            } else if (Set.of("http", "im_bot", "file_download", "file_upload").contains(n.kind()) && !rawUrl.isBlank()) {
                // static URL is allowed and already validated above
            } else {
                throw new Problem(422, "CONNECTION_REQUIRED");
            }
        }
        return result;
    }

    private record NodeSpecResult(boolean external) {}

    private NodeSpecResult spec(String kind) {
        return NodeCatalog.find(kind).map(s -> new NodeSpecResult(s.external())).orElse(null);
    }

    private static void validateStaticHttpUrl(String url) {
        try {
            var uri = URI.create(url);
            if (uri.getHost() == null || uri.getUserInfo() != null || !Set.of("http", "https").contains(uri.getScheme()))
                throw new Problem(422, "BAD_ENDPOINT");
        } catch (IllegalArgumentException ex) {
            throw new Problem(422, "BAD_ENDPOINT");
        }
    }

    private static void checkConnectionKind(String nodeKind, ConnectionRecord conn) {
        Set<String> allowed = switch (nodeKind) {
            case "http", "file_download", "file_upload" -> Set.of("http", "webhook", "data_mcp");
            case "soap" -> Set.of("soap");
            case "im_bot" -> Set.of("im_bot", "http", "webhook");
            case "email_send" -> Set.of("smtp");
            case "tcp" -> Set.of("tcp");
            case "sftp_read", "sftp_write" -> Set.of("sftp");
            case "ftp_read", "ftp_write" -> Set.of("ftp");
            case "postgres" -> Set.of("postgres");
            case "mysql" -> Set.of("mysql");
            case "doris" -> Set.of("doris");
            case "jdbc_write", "sql_execute" -> Set.of("postgres", "mysql", "doris");
            case "compensate" -> Set.of("http", "webhook", "postgres", "mysql", "doris");
            case "kafka_send" -> Set.of("kafka");
            case "rabbitmq_send" -> Set.of("rabbitmq");
            case "rocketmq_send" -> Set.of("rocketmq");
            case "mqtt_send" -> Set.of("mqtt");
            case "jms_send" -> Set.of("jms");
            case "dubbo" -> Set.of("dubbo");
            default -> Set.of();
        };
        if (!allowed.isEmpty() && !allowed.contains(conn.kind()))
            throw new Problem(422, "CONNECTION_KIND_MISMATCH",
                    "节点 " + nodeKind + " 不能使用 " + conn.kind() + " 连接");
    }

    public FlowEngine scoped(Map<String, ConnectionRecord> snapshot, Effects log) {
        return new FlowEngine(connections, json, dataQuery, subflows, plugins, Map.copyOf(snapshot), log, subject, 0);
    }

    public FlowEngine scoped(Map<String, ConnectionRecord> snapshot, Effects log, String executionSubject) {
        return new FlowEngine(connections, json, dataQuery, subflows, plugins, Map.copyOf(snapshot), log, executionSubject, 0);
    }

    private ConnectionRecord connection(String id) {
        if (pinned == null) return connections.require(id);
        if (!pinned.containsKey(id)) throw new Problem(409, "CONNECTION_CHANGED");
        return pinned.get(id);
    }

    public record Step(String nodeId, String nodeName, String category, String status, long durationMs,
                       Object output, String error) {}

    public record PendingApproval(
            String nodeId, String nodeLabel, String summary, String targetSystem,
            String riskTier, Map<String, Object> dryRunDiff) {}

    public record PendingWait(
            String nodeId, String nodeLabel, String kind, String token, long expiresAt, String callbackPath) {}

    public record RunResult(
            String status, Object output, List<Step> steps, String error,
            PendingApproval pending, PendingWait pendingWait, String pendingNodeId, long durationMs) {
        public RunResult(String status, Object output, List<Step> steps, String error,
                         PendingApproval pending, String pendingNodeId, long durationMs) {
            this(status, output, steps, error, pending, null, pendingNodeId, durationMs);
        }
    }

    public RunResult run(JsonNode dsl, Map<String, Object> input, boolean dryRun, String riskTier) {
        FlowPolicy.validate(dsl, riskTier);
        return execute(dsl, input, dryRun, riskTier, new ArrayList<>(), new LinkedHashMap<>(),
                null, null, new HashSet<>(), new LinkedHashMap<>());
    }

    public RunResult resume(JsonNode dsl, Map<String, Object> input, List<Step> priorSteps,
                            String approvedNodeId, Map<String, Object> approvalOutput,
                            boolean dryRun, String riskTier) {
        FlowPolicy.validate(dsl, riskTier);
        List<Step> steps = new ArrayList<>(priorSteps == null ? List.of() : priorSteps);
        Map<String, Object> stepOutputs = new LinkedHashMap<>();
        Set<String> executed = new HashSet<>();
        for (Step s : steps) {
            stepOutputs.put(s.nodeId(), wrap(s.output()));
            executed.add(s.nodeId());
        }
        NodeDef approvalNode = Dsl.nodes(dsl).stream()
                .filter(n -> n.id().equals(approvedNodeId)).findFirst().orElse(null);
        if (approvalNode == null || !"approval".equals(approvalNode.kind())
                || !"approved".equals(approvalOutput.get("decision")))
            throw new Problem(409, "INVALID_APPROVAL");
        steps.add(new Step(approvedNodeId, approvalNode.label(), "control", "success", 0, approvalOutput, null));
        stepOutputs.put(approvedNodeId, wrap(approvalOutput));
        executed.add(approvedNodeId);

        Deque<String> queue = new ArrayDeque<>();
        for (EdgeDef e : Dsl.edges(dsl)) {
            if (e.source().equals(approvedNodeId) && !isErrorLabel(e.label())) queue.add(e.target());
        }
        Map<String, Object> variables = reconstructVariables(dsl, steps);
        return execute(dsl, input, dryRun, riskTier, steps, stepOutputs, queue,
                System.currentTimeMillis(), executed, variables);
    }

    public RunResult resumeWait(JsonNode dsl, Map<String, Object> input, List<Step> priorSteps,
                                String waitedNodeId, Map<String, Object> payload,
                                boolean dryRun, String riskTier) {
        FlowPolicy.validate(dsl, riskTier);
        NodeDef waited = Dsl.nodes(dsl).stream().filter(n -> n.id().equals(waitedNodeId)).findFirst()
                .orElseThrow(() -> new Problem(409, "INVALID_WAIT_NODE"));
        if (!Set.of("async_queue", "async_callback").contains(waited.kind()))
            throw new Problem(409, "INVALID_WAIT_NODE");
        List<Step> steps = new ArrayList<>(priorSteps == null ? List.of() : priorSteps);
        Map<String, Object> stepOutputs = new LinkedHashMap<>();
        Set<String> executed = new HashSet<>();
        for (Step s : steps) {
            stepOutputs.put(s.nodeId(), wrap(s.output()));
            executed.add(s.nodeId());
        }
        steps.add(new Step(waitedNodeId, waited.label(), waited.category(), "success", 0, payload, null));
        stepOutputs.put(waitedNodeId, wrap(payload));
        executed.add(waitedNodeId);
        Deque<String> queue = new ArrayDeque<>();
        for (EdgeDef e : Dsl.edges(dsl)) {
            if (e.source().equals(waitedNodeId) && !isErrorLabel(e.label())) queue.add(e.target());
        }
        Map<String, Object> variables = reconstructVariables(dsl, steps);
        return execute(dsl, input, dryRun, riskTier, steps, stepOutputs, queue,
                System.currentTimeMillis(), executed, variables);
    }

    private Map<String, Object> reconstructVariables(JsonNode dsl, List<Step> steps) {
        Map<String, String> kinds = new LinkedHashMap<>();
        for (NodeDef n : Dsl.nodes(dsl)) kinds.put(n.id(), n.kind());
        Map<String, Object> variables = new LinkedHashMap<>();
        for (Step s : steps) {
            if (!"variable_set".equals(kinds.get(s.nodeId()))) continue;
            if (s.output() instanceof Map<?, ?> map && map.get("variables") instanceof Map<?, ?> vars) {
                variables.clear();
                for (var e : vars.entrySet()) variables.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return variables;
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
            Set<String> executed,
            Map<String, Object> variables) {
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
            JsonNode cfg = node.config() == null ? json.createObjectNode() : node.config();

            Map<String, Object> root = new LinkedHashMap<>();
            root.put("input", input);
            root.put("steps", stepOutputs);
            root.put("vars", variables);
            root.put("last", lastOutput);

            if ("async_queue".equals(node.kind()) || "async_callback".equals(node.kind())) {
                if (!dryRun) {
                    if (effects == null) throw new Problem(409, "EXECUTION_CONTEXT_REQUIRED");
                    int ttl = clamp(cfg.path("timeoutSec").asInt(900), 10, 86400);
                    WaitTicket ticket = effects.wait(nodeId, node.kind(), ttl);
                    PendingWait pendingWait = new PendingWait(nodeId, node.label(), node.kind(),
                            ticket.token(), ticket.expiresAt(), ticket.callbackPath());
                    return new RunResult("WAITING_CALLBACK", lastOutput, steps, null, null, pendingWait, nodeId,
                            System.currentTimeMillis() - startMs);
                }
            }

            if ("approval".equals(node.kind())) {
                String msgTemplate = cfg.path("message").asText("");
                Object resolvedMessage = msgTemplate.isBlank()
                        ? node.label() : ExprEvaluator.resolveTemplate(msgTemplate, root);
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
                        targetSystem.isBlank() ? "待确认的下游系统" : targetSystem, riskTier, diff);
                return new RunResult("WAITING_APPROVAL", lastOutput, steps, null, pending, nodeId,
                        System.currentTimeMillis() - startMs);
            }

            long nodeStart = System.currentTimeMillis();
            try {
                if ("switch".equals(node.kind())) {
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
                    if (chosenEdges.isEmpty()) chosenEdges = outgoing.stream().filter(e -> e.label() == null).toList();
                    for (EdgeDef e : chosenEdges) queue.add(e.target());
                    continue;
                }

                if (FlowPolicy.effect(node.kind()) && "high_risk".equals(riskTier) && initialQueue == null)
                    throw new Problem(403, "APPROVAL_REQUIRED");
                Object output = guardedNode(node, root, input, dryRun, stepOutputs, variables);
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
                if (ex instanceof IOException || ex instanceof InterruptedException || ex instanceof java.sql.SQLException
                        || (ex instanceof Problem p && (p.status() == 403 || p.status() == 409 || p.status() >= 500)))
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
                                throw new Problem(409, "UNCONFIRMED_COMPENSATION");
                            Object co = guardedNode(cnode, root, input, false, stepOutputs, variables);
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
        return new RunResult("SUCCESS", lastOutput, steps, null, null, null, System.currentTimeMillis() - startMs);
    }

    private Object guardedNode(NodeDef node, Map<String, Object> root, Object input, boolean dryRun,
                               Map<String, Object> outputs, Map<String, Object> variables) throws Exception {
        if (dryRun || !FlowPolicy.effect(node.kind()))
            return executeNode(node, root, input, dryRun, outputs, variables);
        if (effects == null) throw new Problem(409, "EXECUTION_CONTEXT_REQUIRED");
        effects.before(node.id());
        Map<String, Object> guardedRoot = new LinkedHashMap<>(root);
        guardedRoot.put("operationId", Crypto.sha256Hex(effects.operation() + "/" + node.id()));
        Object result = executeNode(node, guardedRoot, input, false, outputs, variables);
        effects.confirmed(node.id());
        return result;
    }

    private Object executeNode(NodeDef node, Map<String, Object> root, Object rawInput, boolean dryRun,
                               Map<String, Object> stepOutputs, Map<String, Object> variables) throws Exception {
        JsonNode cfg = node.config() == null ? json.createObjectNode() : node.config();
        Map<String, Object> inputMap = asMap(rawInput);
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
                if (!errors.isEmpty()) throw new Problem(422, "VALIDATION_FAILED", formatErrors(errors));
                yield Map.of("valid", true);
            }
            case "xml_json" -> {
                String mode = cfg.path("mode").asText("json_to_xml");
                if ("xml_to_json".equals(mode)) {
                    String xml = cfg.path("xml").asText("");
                    if (xml.isBlank()) {
                        Object candidate = root.get("last") != null ? root.get("last") : rawInput;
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
            case "variable_set" -> handleVariableSet(cfg, root, variables);
            case "field_value_map" -> handleFieldValueMap(cfg, root, inputMap);
            case "data_filter" -> handleDataFilter(cfg, root);
            case "data_transform" -> handleDataTransform(cfg, root);
            case "template_render" -> handleTemplateRender(cfg, root);
            case "response_crop" -> handleResponseCrop(cfg, root);
            case "return_data" -> handleReturnData(cfg, root, inputMap);
            case "data_merge" -> handleDataMerge(cfg, root);
            case "data_split" -> handleDataSplit(cfg, root);
            case "note" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("note", cfg.path("text").asText(""));
                out.put("passthrough", root.get("last"));
                yield out;
            }
            case "mock_response" -> Map.of("mock", ExprEvaluator.resolveTemplate(
                    json.convertValue(cfg.get("response"), Object.class), root));
            case "debug_log" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("logged", true);
                out.put("label", cfg.path("label").asText("debug"));
                out.put("value", cfg.has("value")
                        ? ExprEvaluator.resolveTemplate(json.convertValue(cfg.get("value"), Object.class), root)
                        : root.get("last"));
                yield out;
            }
            case "http" -> handleHttp(node, cfg, root, dryRun);
            case "soap" -> handleSoap(node, cfg, root, inputMap, dryRun);
            case "im_bot" -> handleImBot(node, cfg, root, dryRun);
            case "email_send" -> handleEmail(node, cfg, root, dryRun);
            case "postgres", "mysql", "doris", "sql_execute" -> handleJdbc(node, cfg, root, dryRun);
            case "jdbc_write" -> handleJdbcWrite(node, cfg, root, dryRun);
            case "data_query" -> handleDataQuery(node, cfg, dryRun);
            case "tcp" -> handleTcp(node, cfg, root, dryRun);
            case "sftp_read", "sftp_write" -> handleSftp(node, cfg, root, dryRun);
            case "ftp_read", "ftp_write" -> handleFtp(node, cfg, root, dryRun);
            case "file_download", "file_upload" -> handleFileTransfer(node, cfg, root, dryRun);
            case "kafka_send" -> handleKafka(node, cfg, root, dryRun);
            case "rabbitmq_send" -> handleRabbit(node, cfg, root, dryRun);
            case "rocketmq_send" -> handleRocket(node, cfg, root, dryRun);
            case "mqtt_send" -> handleMqtt(node, cfg, root, dryRun);
            case "jms_send" -> handleJms(node, cfg, root, dryRun);
            case "dubbo" -> handlePlugin(node, cfg, root, dryRun);
            case "compensate" -> handleCompensate(node, cfg, root, dryRun);
            case "sub_process" -> handleSubProcess(node, cfg, rawInput, dryRun);
            case "async_queue", "async_callback" -> dryRunSkip(node.kind(), node);
            case "delay" -> handleDelay(node, cfg, dryRun);
            case "switch" -> null; // handled in main loop
            case "approval" -> null; // handled in main loop
            default -> throw new Problem(400, "UNKNOWN_NODE_KIND", "未知节点类型: " + node.kind());
        };
    }

    private Object handleSubProcess(NodeDef node, JsonNode cfg, Object rawInput, boolean dryRun) throws Exception {
        String flowId = cfg.path("flowId").asText("");
        if (dryRun) {
            Map<String, Object> out = dryRunSkip("sub_process", node);
            out.put("flowId", flowId);
            return out;
        }
        if (subflows == null) throw new Problem(503, "SUBFLOW_UNAVAILABLE", "子流程执行器不可用");
        if (subflowDepth >= MAX_SUBFLOW_DEPTH)
            throw new Problem(422, "SUBFLOW_DEPTH_EXCEEDED", "子流程嵌套超过最大深度 " + MAX_SUBFLOW_DEPTH);
        SubflowResolver.Resolved resolved = subflows.resolve(flowId);
        FlowPolicy.validate(resolved.dsl(), resolved.riskTier());
        rejectUnsupportedSubflowNodes(resolved.dsl());
        Effects nestedEffects = prefixEffects(effects, node.id() + ":");
        FlowEngine nested = new FlowEngine(connections, json, dataQuery, subflows, plugins,
                pinned, nestedEffects, subject, subflowDepth + 1);
        RunResult result = nested.execute(resolved.dsl(), asMap(rawInput), false, resolved.riskTier(),
                new ArrayList<>(), new LinkedHashMap<>(), null, null, new HashSet<>(), new LinkedHashMap<>());
        if (!"SUCCESS".equals(result.status())) {
            throw new Problem(409, "SUBFLOW_" + result.status(),
                    result.error() == null ? "子流程未成功执行: " + result.status() : result.error());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subflow", flowId);
        out.put("revision", resolved.revision());
        out.put("result", result.output());
        out.put("steps", result.steps());
        return out;
    }

    private static void rejectUnsupportedSubflowNodes(JsonNode dsl) {
        for (NodeDef n : Dsl.nodes(dsl)) {
            if (Set.of("approval", "async_queue", "async_callback", "compensate", "mock_response", "debug_log")
                    .contains(n.kind()))
                throw new Problem(422, "SUBPROCESS_UNSUPPORTED",
                        "子流程不能包含审批、异步等待、补偿或调试节点: " + n.kind());
            if (NodeCatalog.isDebugOnly(n.kind()))
                throw new Problem(422, "SUBPROCESS_UNSUPPORTED", "子流程不能包含调试节点: " + n.kind());
        }
    }

    private static Effects prefixEffects(Effects base, String prefix) {
        if (base == null) return null;
        return new Effects() {
            @Override public void before(String nodeId) { base.before(prefix + nodeId); }
            @Override public void confirmed(String nodeId) { base.confirmed(prefix + nodeId); }
            @Override public String operation() { return base.operation(); }
        };
    }

    /* ---------------- transform nodes ---------------- */

    private Object handleVariableSet(JsonNode cfg, Map<String, Object> root, Map<String, Object> variables) {
        JsonNode defs = cfg.path("variables");
        if (defs.isObject()) {
            var fields = defs.fields();
            while (fields.hasNext()) {
                var e = fields.next();
                String name = e.getKey();
                if (!name.matches("[A-Za-z_][A-Za-z0-9_]{0,62}"))
                    throw new Problem(422, "INVALID_VARIABLES", "变量名不合法: " + name);
                JsonNode def = e.getValue();
                String op = "set";
                JsonNode raw = def;
                if (def.isObject() && def.has("op")) {
                    op = def.path("op").asText("set");
                    raw = def.get("value");
                }
                Object value = raw == null || raw.isNull() ? null
                        : ExprEvaluator.resolveTemplate(json.convertValue(raw, Object.class), root);
                applyVariable(variables, name, op, value);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("variables", new LinkedHashMap<>(variables));
        return out;
    }

    private static void applyVariable(Map<String, Object> variables, String name, String op, Object value) {
        switch (op) {
            case "set" -> variables.put(name, value);
            case "increment" -> {
                BigDecimal current = toDecimal(variables.get(name));
                BigDecimal add = toDecimal(value);
                BigDecimal next = current.add(add);
                variables.put(name, next.stripTrailingZeros().scale() <= 0 ? next.longValue() : next);
            }
            case "append" -> {
                List<Object> list = new ArrayList<>();
                Object old = variables.get(name);
                if (old instanceof List<?> l) list.addAll(l);
                else if (old != null) list.add(old);
                list.add(value);
                variables.put(name, list);
            }
            case "merge" -> {
                Map<String, Object> merged = new LinkedHashMap<>();
                if (variables.get(name) instanceof Map<?, ?> old) old.forEach((k, v) -> merged.put(String.valueOf(k), v));
                if (value instanceof Map<?, ?> add) add.forEach((k, v) -> merged.put(String.valueOf(k), v));
                variables.put(name, merged);
            }
            default -> throw new Problem(422, "INVALID_VARIABLES", "未知变量操作: " + op);
        }
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new Problem(422, "INVALID_VARIABLES", "变量递增需要数字");
        }
    }

    private Object handleFieldValueMap(JsonNode cfg, Map<String, Object> root, Map<String, Object> inputMap) throws Exception {
        String source = cfg.path("source").asText("input");
        Object src = resolveSource(root, source, inputMap);
        if (!(src instanceof Map<?, ?> map)) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("data", src);
            return out;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        map.forEach((k, v) -> data.put(String.valueOf(k), v));
        JsonNode mappings = cfg.path("mappings");
        boolean keep = cfg.path("keepUnmapped").asBoolean(true);
        if (mappings.isObject()) {
            mappings.fields().forEachRemaining(entry -> {
                String field = entry.getKey();
                JsonNode mapNode = entry.getValue();
                Object current = data.get(field);
                if (current == null) return;
                String key = String.valueOf(current);
                if (mapNode.isObject() && mapNode.has(key)) {
                    data.put(field, json.convertValue(mapNode.get(key), Object.class));
                } else if (mapNode.isObject() && mapNode.has("__default")) {
                    data.put(field, json.convertValue(mapNode.get("__default"), Object.class));
                } else if (!keep) {
                    data.remove(field);
                }
            });
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", data);
        return out;
    }

    private Object handleDataFilter(JsonNode cfg, Map<String, Object> root) throws Exception {
        Object source = resolveSource(root, cfg.path("source").asText("input.items"), null);
        if (source == null) source = root.get("last") instanceof List<?> ? root.get("last") : root.get("input");
        if (!(source instanceof List<?> list))
            throw new Problem(422, "INVALID_DATA_SOURCE", "数据过滤器的来源不是数组");
        int max = clamp(cfg.path("maxItems").asInt(1000), 1, 2000);
        boolean truncated = list.size() > max;
        String condition = cfg.path("condition").asText("true");
        List<Object> items = new ArrayList<>();
        int limit = Math.min(list.size(), max);
        for (int i = 0; i < limit; i++) {
            Object item = list.get(i);
            Map<String, Object> scope = new LinkedHashMap<>(root);
            scope.put("item", item);
            scope.put("value", item);
            scope.put("index", i);
            if (ExprEvaluator.evalBool(condition, scope)) items.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("count", items.size());
        out.put("truncated", truncated);
        return out;
    }

    private Object handleDataTransform(JsonNode cfg, Map<String, Object> root) throws Exception {
        Object source = resolveSource(root, cfg.path("source").asText("input"), null);
        JsonNode ops = cfg.path("operations");
        if (!ops.isArray()) throw new Problem(422, "INVALID_OPERATIONS", "operations 必须是数组");
        Object result;
        if (source instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            int limit = Math.min(list.size(), 1000);
            for (int i = 0; i < limit; i++) out.add(applyTransformOps(list.get(i), ops));
            result = out;
        } else {
            result = applyTransformOps(source, ops);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", result);
        out.put("truncated", source instanceof List<?> l && l.size() > 1000);
        return out;
    }

    private Object applyTransformOps(Object value, JsonNode ops) {
        if (value == null) return null;
        if (value instanceof Map<?, ?> original) {
            Map<String, Object> data = new LinkedHashMap<>();
            original.forEach((k, v) -> data.put(String.valueOf(k), v));
            for (JsonNode op : ops) {
                if (!op.isObject()) throw new Problem(422, "INVALID_OPERATIONS");
                String kind = op.path("op").asText("");
                String field = op.path("field").asText("");
                switch (kind) {
                    case "trim", "lowercase", "uppercase" -> {
                        if (!field.isBlank() && data.get(field) instanceof String s) {
                            data.put(field, switch (kind) {
                                case "trim" -> s.trim();
                                case "lowercase" -> s.toLowerCase(Locale.ROOT);
                                default -> s.toUpperCase(Locale.ROOT);
                            });
                        }
                    }
                    case "round" -> {
                        if (!field.isBlank() && data.get(field) != null) {
                            try {
                                int scale = clamp(op.path("scale").asInt(2), 0, 6);
                                data.put(field, new BigDecimal(String.valueOf(data.get(field)))
                                        .setScale(scale, java.math.RoundingMode.HALF_UP));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    case "default" -> {
                        if (!field.isBlank() && (data.get(field) == null || String.valueOf(data.get(field)).isBlank())) {
                            Object val = json.convertValue(op.get("value"), Object.class);
                            data.put(field, val);
                        }
                    }
                    case "rename" -> {
                        String to = op.path("to").asText("");
                        if (!field.isBlank() && data.containsKey(field) && to.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) {
                            data.put(to, data.remove(field));
                        }
                    }
                    case "remove" -> {
                        if (!field.isBlank()) data.remove(field);
                    }
                    case "mask" -> {
                        if (!field.isBlank() && data.get(field) != null) {
                            String s = String.valueOf(data.get(field));
                            int keepStart = clamp(op.path("keepStart").asInt(1), 0, 32);
                            int keepEnd = clamp(op.path("keepEnd").asInt(1), 0, 32);
                            char ch = op.path("char").asText("*").isEmpty() ? '*' : op.path("char").asText().charAt(0);
                            if (s.length() <= keepStart + keepEnd) {
                                data.put(field, String.valueOf(ch).repeat(s.length()));
                            } else {
                                data.put(field, s.substring(0, keepStart) + String.valueOf(ch).repeat(s.length() - keepStart - keepEnd)
                                        + (keepEnd > 0 ? s.substring(s.length() - keepEnd) : ""));
                            }
                        }
                    }
                    case "replace" -> {
                        if (!field.isBlank() && data.get(field) != null) {
                            data.put(field, String.valueOf(data.get(field)).replace(
                                    op.path("from").asText(""), op.path("to").asText("")));
                        }
                    }
                    default -> throw new Problem(422, "INVALID_OPERATIONS", "未知清洗操作: " + kind);
                }
            }
            return data;
        }
        return value;
    }

    private Object handleTemplateRender(JsonNode cfg, Map<String, Object> root) {
        Object value = ExprEvaluator.resolveTemplate(cfg.path("template").asText(""), root);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", value == null ? "" : String.valueOf(value));
        out.put("value", value);
        return out;
    }

    private Object handleResponseCrop(JsonNode cfg, Map<String, Object> root) throws Exception {
        Object source = resolveSource(root, cfg.path("source").asText("last"), null);
        List<String> include = stringList(cfg.path("include"));
        List<String> exclude = stringList(cfg.path("exclude"));
        int maxLen = clamp(cfg.path("maxStringLength").asInt(0), 0, 10000);
        return cropValue(source, include, exclude, maxLen, 0);
    }

    private Object cropValue(Object value, List<String> include, List<String> exclude, int maxLen, int depth) {
        if (value == null || depth > 8) return value;
        if (value instanceof String s) return maxLen > 0 && s.length() > maxLen ? s.substring(0, maxLen) : s;
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (var e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (!include.isEmpty() && !include.contains(key)) continue;
                if (exclude.contains(key)) continue;
                out.put(key, cropValue(e.getValue(), List.of(), List.of(), maxLen, depth + 1));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) out.add(cropValue(item, List.of(), List.of(), maxLen, depth + 1));
            return out;
        }
        return value;
    }

    private Object handleReturnData(JsonNode cfg, Map<String, Object> root, Map<String, Object> inputMap) {
        Map<String, Object> out = new LinkedHashMap<>();
        String sourcePath = cfg.path("source").asText("");
        if (!sourcePath.isBlank()) {
            Object source = resolveSource(root, sourcePath, inputMap);
            if (source instanceof Map<?, ?> map) map.forEach((k, v) -> out.put(String.valueOf(k), v));
        }
        JsonNode fields = cfg.path("fields");
        if (fields.isObject()) {
            fields.fields().forEachRemaining(e ->
                    out.put(e.getKey(), ExprEvaluator.resolveTemplate(json.convertValue(e.getValue(), Object.class), root)));
        }
        return out;
    }

    private Object handleDataMerge(JsonNode cfg, Map<String, Object> root) throws Exception {
        JsonNode sources = cfg.path("sources");
        if (!sources.isArray() || sources.isEmpty())
            throw new Problem(422, "INVALID_MERGE", "sources 必须是非空数组");
        String mode = cfg.path("mode").asText("array");
        int max = clamp(cfg.path("maxItems").asInt(1000), 1, 2000);
        if ("object".equals(mode)) {
            Map<String, Object> merged = new LinkedHashMap<>();
            for (JsonNode s : sources) {
                Object value = resolveSource(root, s.asText(""), null);
                if (!(value instanceof Map<?, ?> map))
                    throw new Problem(422, "INVALID_MERGE", "object 模式来源必须是对象: " + s.asText());
                map.forEach((k, v) -> merged.put(String.valueOf(k), v));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("data", merged);
            return out;
        }
        List<Object> items = new ArrayList<>();
        boolean truncated = false;
        for (JsonNode s : sources) {
            Object value = resolveSource(root, s.asText(""), null);
            if (!(value instanceof List<?> list))
                throw new Problem(422, "INVALID_MERGE", "array 模式来源必须是数组: " + s.asText());
            for (Object item : list) {
                if (items.size() >= max) {
                    truncated = true;
                    break;
                }
                items.add(item);
            }
            if (truncated) break;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("count", items.size());
        out.put("truncated", truncated);
        return out;
    }

    private Object handleDataSplit(JsonNode cfg, Map<String, Object> root) throws Exception {
        Object source = resolveSource(root, cfg.path("source").asText("input.items"), null);
        if (!(source instanceof List<?> list))
            throw new Problem(422, "INVALID_DATA_SOURCE", "数据拆分的来源不是数组");
        int size = clamp(cfg.path("chunkSize").asInt(100), 1, 500);
        int max = clamp(cfg.path("maxItems").asInt(2000), 1, 2000);
        int limit = Math.min(list.size(), max);
        List<List<Object>> chunks = new ArrayList<>();
        for (int i = 0; i < limit; i += size) {
            List<Object> chunk = new ArrayList<>();
            for (int j = i; j < Math.min(i + size, limit); j++) chunk.add(list.get(j));
            chunks.add(chunk);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("chunks", chunks);
        out.put("count", chunks.size());
        out.put("items", limit);
        out.put("truncated", list.size() > max);
        return out;
    }

    private Object resolveSource(Map<String, Object> root, String path, Map<String, Object> fallback) {
        if (path == null || path.isBlank()) return fallback != null ? fallback : root.get("last");
        return ExprEvaluator.readPath(root, path);
    }

    private static List<String> stringList(JsonNode node) {
        if (!node.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode n : node) if (n.isTextual()) out.add(n.asText());
        return out;
    }

    /* ---------------- connector nodes ---------------- */

    private Map<String, Object> handleHttp(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        String method = cfg.path("method").asText("POST").toUpperCase(Locale.ROOT);
        String rawPath = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("path").asText(""), root));
        String rawUrl = cfg.hasNonNull("url")
                ? String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("url").asText(), root)) : "";
        String url;
        if (!rawUrl.isBlank()) {
            url = rawUrl;
        } else if (dryRun && cfg.path("connectionId").asText("").isBlank()) {
            Map<String, Object> out = dryRunSkip("http", node);
            out.put("method", method);
            return out;
        } else {
            ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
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
                    String.valueOf(ExprEvaluator.resolveTemplate(e.getValue().asText(""), root))));
        }
        JsonNode query = cfg.path("query");
        if (query.isObject() && !query.isEmpty()) {
            StringBuilder sb = new StringBuilder(url);
            boolean first = !url.contains("?");
            var fields = query.fields();
            while (fields.hasNext()) {
                var e = fields.next();
                Object val = ExprEvaluator.resolveTemplate(e.getValue().isTextual()
                        ? e.getValue().asText() : json.convertValue(e.getValue(), Object.class), root);
                if (val == null) continue;
                sb.append(first ? '?' : '&').append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                        .append('=').append(URLEncoder.encode(String.valueOf(val), StandardCharsets.UTF_8));
                first = false;
            }
            url = sb.toString();
        }
        Object body = null;
        if (cfg.has("bodyJson")) {
            Object raw = json.convertValue(cfg.get("bodyJson"), Object.class);
            body = ExprEvaluator.resolveTemplate(raw, root);
        } else if (cfg.hasNonNull("bodyText")) {
            body = ExprEvaluator.resolveTemplate(cfg.get("bodyText").asText(), root);
        }
        int timeout = clamp(cfg.path("timeoutMs").asInt(12000), 100, 30000);
        Map<String, Object> out = httpCall(root, method, url, headers, body, "application/json", timeout);
        String responsePath = cfg.path("responsePath").asText("");
        if (!responsePath.isBlank() && out.get("body") != null) {
            out.put("data", ExprEvaluator.readPath(out.get("body"), responsePath));
        }
        return out;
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
        if (cfg.hasNonNull("envelopeTemplate") && !cfg.path("envelopeTemplate").asText("").isBlank()) {
            envelope = String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("envelopeTemplate").asText(), root));
        } else {
            envelope = "<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                    + "<soapenv:Header/><soapenv:Body><" + XML_TAG(operation) + ">"
                    + innerXml(input) + "</" + XML_TAG(operation) + "></soapenv:Body></soapenv:Envelope>";
        }
        return httpCall(root, "POST", conn.endpoint(), Map.of(), envelope, "text/xml; charset=utf-8", 12000);
    }

    private Map<String, Object> handleImBot(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("im_bot", node);
        String url = cfg.path("url").asText("");
        if (url.isBlank()) {
            ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
            url = conn.endpoint();
        }
        String provider = cfg.path("provider").asText("feishu");
        Object msgResolved = ExprEvaluator.resolveTemplate(cfg.path("message").asText("业务写入通知"), root);
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (provider) {
            case "dingtalk", "wecom" -> {
                payload.put("msgtype", "text");
                payload.put("text", Map.of("content", String.valueOf(msgResolved)));
            }
            case "generic" -> {
                if (cfg.path("bodyJson").isObject()) {
                    payload.putAll(asMap(ExprEvaluator.resolveTemplate(
                            json.convertValue(cfg.get("bodyJson"), Object.class), root)));
                } else {
                    payload.put("text", String.valueOf(msgResolved));
                }
            }
            default -> {
                payload.put("msg_type", "text");
                payload.put("content", Map.of("text", String.valueOf(msgResolved)));
            }
        }
        Map<String, Object> result = httpCall(root, "POST", url, Map.of(), payload, "application/json", 12000);
        Object body = result.get("body");
        if (body instanceof Map<?, ?> b) {
            Object code = b.get("code");
            if (code == null) code = b.get("errcode");
            if (code instanceof Number n && n.intValue() != 0)
                throw new Problem(502, "NOTIFY_REJECTED", "通知服务拒绝消息: " + n);
        }
        return result;
    }

    private Map<String, Object> handleEmail(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("email_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        URI endpoint = URI.create(conn.endpoint());
        String scheme = endpoint.getScheme() == null ? "smtp" : endpoint.getScheme().toLowerCase(Locale.ROOT);
        if (!Set.of("smtp", "smtps").contains(scheme)) throw new Problem(422, "BAD_ENDPOINT");
        String host = endpoint.getHost();
        if (host == null) throw new Problem(422, "BAD_ENDPOINT");
        int port = endpoint.getPort() > 0 ? endpoint.getPort() : ("smtps".equals(scheme) ? 465 : 587);
        String username = str(conn.config().get("username"));
        String password = str(conn.config().get("password"));
        boolean tls = !"smtps".equals(scheme) && cfg.path("startTls").asBoolean(true);
        Properties props = new Properties();
        String prefix = "smtps".equals(scheme) ? "mail.smtps." : "mail.smtp.";
        props.put(prefix + "host", host);
        props.put(prefix + "port", String.valueOf(port));
        props.put(prefix + "connectiontimeout", "8000");
        props.put(prefix + "timeout", "8000");
        props.put(prefix + "writetimeout", "8000");
        if (!username.isBlank()) props.put(prefix + "auth", "true");
        if ("smtp".equals(scheme) && tls) {
            props.put("mail.smtp.starttls.enable", "true");
            props.put("mail.smtp.starttls.required", "true");
        }
        var session = jakarta.mail.Session.getInstance(props, username.isBlank() ? null : new Authenticator() {
            @Override protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(username, password);
            }
        });
        MimeMessage message = new MimeMessage(session);
        String from = username.contains("@") ? username : "provid-mcp@localhost";
        message.setFrom(new InternetAddress(from));
        Object toRaw = ExprEvaluator.resolveTemplate(json.convertValue(cfg.get("to"), Object.class), root);
        List<String> recipients = new ArrayList<>();
        if (toRaw instanceof List<?> list) {
            for (Object item : list) if (item != null) recipients.add(String.valueOf(item).trim());
        } else if (toRaw != null) {
            for (String s : String.valueOf(toRaw).split(",")) if (!s.isBlank()) recipients.add(s.trim());
        }
        if (recipients.isEmpty()) throw new Problem(422, "RECIPIENT_REQUIRED");
        List<InternetAddress> addresses = new ArrayList<>();
        for (String r : recipients) addresses.add(new InternetAddress(r));
        message.setRecipients(jakarta.mail.Message.RecipientType.TO, addresses.toArray(InternetAddress[]::new));
        String subject = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("subject").asText(""), root));
        String body = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("body").asText(""), root));
        message.setSubject(subject, "UTF-8");
        if (cfg.path("html").asBoolean(false)) message.setContent(body, "text/html; charset=UTF-8");
        else message.setText(body, "UTF-8");
        Transport.send(message);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", true);
        out.put("recipients", recipients);
        out.put("subject", subject);
        return out;
    }

    private Map<String, Object> handleDelay(NodeDef node, JsonNode cfg, boolean dryRun) {
        int ms = cfg.path("milliseconds").asInt(1000);
        if (ms < 0 || ms > 30000) throw new Problem(422, "BAD_DELAY");
        if (dryRun) {
            Map<String, Object> out = dryRunSkip("delay", node);
            out.put("milliseconds", ms);
            return out;
        }
        if (ms > 0) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Problem(409, "DELAY_INTERRUPTED", "延时等待被中断");
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("waitedMs", ms);
        return out;
    }

    private Map<String, Object> handleDataQuery(NodeDef node, JsonNode cfg, boolean dryRun) {
        if (dryRun) return dryRunSkip("data_query", node);        if (dataQuery == null || subject == null || subject.isBlank() || "@console".equals(subject))
            throw new Problem(403, "SUBJECT_KEY_REQUIRED", "受控数据查询节点需要业务主体密钥调用");
        Map<String, Object> result = dataQuery.query(subject, cfg.path("serviceId").asText(),
                cfg.path("db").asText(""), cfg.path("sql").asText());
        return result;
    }

    private Map<String, Object> handleJdbc(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        var command = SqlCommand.compile(cfg.path("sql").asText(""));
        String normalized = command.sql().trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("select") || normalized.startsWith("with") || normalized.startsWith("show"))
            throw new Problem(422, "READ_SQL_FORBIDDEN", "写入节点不允许执行查询 SQL，请使用受控数据查询节点");
        if (dryRun) return dryRunSkip(node.kind(), node);
        var conn = connection(cfg.path("connectionId").asText(""));
        return jdbcExecute(conn, command, root, cfg.path("expectedRows").asInt(1));
    }

    private Map<String, Object> handleJdbcWrite(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("jdbc_write", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        String table = cfg.path("table").asText("");
        if (!table.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw new Problem(422, "INVALID_TABLE");
        int expected = cfg.path("expectedRows").asInt(1);
        if (expected < 1) throw new Problem(422, "BAD_ROW_COUNT");
        JsonNode columnsCfg = cfg.path("columns");
        JsonNode rowsCfg = cfg.path("rows");
        try (Connection c = openJdbc(conn)) {
            c.setAutoCommit(false);
            try {
                if (columnsCfg.isObject() && !columnsCfg.isEmpty()) {
                    List<String> cols = new ArrayList<>();
                    List<Object> values = new ArrayList<>();
                    var fields = columnsCfg.fields();
                    while (fields.hasNext()) {
                        var e = fields.next();
                        if (!e.getKey().matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw new Problem(422, "INVALID_COLUMN");
                        cols.add(e.getKey());
                        Object raw = json.convertValue(e.getValue(), Object.class);
                        values.add(ExprEvaluator.resolveTemplate(raw, root));
                    }
                    String sql = "INSERT INTO " + table + " (" + String.join(",", cols) + ") VALUES ("
                            + String.join(",", java.util.Collections.nCopies(cols.size(), "?")) + ")";
                    int changed;
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setQueryTimeout(12);
                        for (int i = 0; i < values.size(); i++) ps.setObject(i + 1, values.get(i));
                        changed = ps.executeUpdate();
                    }
                    if (changed != expected) throw new Problem(409, "AFFECTED_ROWS_MISMATCH");
                    c.commit();
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("affectedRows", changed);
                    out.put("rows", 1);
                    return out;
                }
                if (!rowsCfg.isArray() || rowsCfg.isEmpty()) throw new Problem(422, "INVALID_COLUMNS");
                if (rowsCfg.size() > 500) throw new Problem(422, "TOO_MANY_ROWS");
                List<String> cols = new ArrayList<>();
                var firstFields = rowsCfg.get(0).fieldNames();
                while (firstFields.hasNext()) {
                    String col = firstFields.next();
                    if (!col.matches("[A-Za-z_][A-Za-z0-9_]{0,62}")) throw new Problem(422, "INVALID_COLUMN");
                    cols.add(col);
                }
                if (cols.isEmpty()) throw new Problem(422, "INVALID_COLUMNS");
                String sql = "INSERT INTO " + table + " (" + String.join(",", cols) + ") VALUES ("
                        + String.join(",", java.util.Collections.nCopies(cols.size(), "?")) + ")";
                int total = 0;
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setQueryTimeout(12);
                    for (JsonNode row : rowsCfg) {
                        if (!row.isObject() || row.size() != cols.size())
                            throw new Problem(422, "INVALID_ROWS", "批量行字段需与第一行保持一致");
                        for (int i = 0; i < cols.size(); i++) {
                            JsonNode cell = row.get(cols.get(i));
                            if (cell == null) throw new Problem(422, "INVALID_ROWS");
                            Object raw = json.convertValue(cell, Object.class);
                            ps.setObject(i + 1, ExprEvaluator.resolveTemplate(raw, root));
                        }
                        int changed = ps.executeUpdate();
                        if (changed != expected) throw new Problem(409, "AFFECTED_ROWS_MISMATCH");
                        total += changed;
                    }
                }
                c.commit();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("affectedRows", total);
                out.put("rows", rowsCfg.size());
                return out;
            } catch (Exception ex) {
                try { c.rollback(); } catch (Exception ignored) {}
                throw ex;
            }
        }
    }

    private Connection openJdbc(ConnectionRecord conn) throws Exception {
        String kind = conn.kind();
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
            }
        }
        if (username != null) props.setProperty("user", username);
        if (password != null) props.setProperty("password", password);
        if (!jdbcUrl.startsWith("jdbc:sqlite:"))
            props.setProperty("connectTimeout", "postgres".equals(kind) ? "6" : "6000");
        return DriverManager.getConnection(jdbcUrl, props);
    }

    private Map<String, Object> jdbcExecute(ConnectionRecord conn, SqlCommand command,
                                            Map<String, Object> root, int expectedRows) throws Exception {
        if (expectedRows < 1) throw new Problem(422, "BAD_ROW_COUNT");
        try (Connection c = openJdbc(conn);
             var st = c.prepareStatement(command.sql())) {
            st.setQueryTimeout(12);
            command.bind(st, root);
            c.setAutoCommit(false);
            try {
                int changed = st.executeUpdate();
                if (changed != expectedRows) throw new Problem(409, "AFFECTED_ROWS_MISMATCH");
                c.commit();
                return Map.of("affectedRows", changed);
            } catch (Exception ex) {
                try { c.rollback(); } catch (Exception ignored) {}
                throw ex;
            }
        }
    }

    private Map<String, Object> handleTcp(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("tcp", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        URI uri = URI.create(conn.endpoint());
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || port <= 0 || port > 65535) throw new Problem(422, "BAD_ENDPOINT");
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        int timeout = clamp(cfg.path("timeoutMs").asInt(3000), 100, 20000);
        int max = clamp(cfg.path("maxResponseBytes").asInt(65536), 1, 1048576);
        boolean expect = cfg.path("expectResponse").asBoolean(true);
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(timeout);
            socket.getOutputStream().write(bytes);
            socket.getOutputStream().flush();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sentBytes", bytes.length);
            if (expect) {
                try (InputStream in = socket.getInputStream()) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[4096];
                    int read;
                    while ((read = in.read(chunk)) != -1) {
                        if (buf.size() + read > max) throw new Problem(413, "RESPONSE_TOO_LARGE");
                        buf.write(chunk, 0, read);
                        if (buf.size() >= max) break;
                    }
                    byte[] response = buf.toByteArray();
                    out.put("response", new String(response, StandardCharsets.UTF_8));
                    out.put("responseBytes", response.length);
                } catch (SocketTimeoutException timeoutEx) {
                    // If some bytes arrived before timeout they are not retrievable here; treat as timeout.
                    throw new Problem(504, "DOWNSTREAM_TIMEOUT", "TCP 响应超时");
                }
            }
            return out;
        }
    }

    private Map<String, Object> handleSftp(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip(node.kind(), node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        URI uri = URI.create(conn.endpoint());
        String host = uri.getHost();
        if (host == null) throw new Problem(422, "BAD_ENDPOINT");
        int port = uri.getPort() > 0 ? uri.getPort() : 22;
        String user = firstNonBlank(str(conn.config().get("username")),
                uri.getUserInfo() == null ? "" : uri.getUserInfo().split(":", 2)[0]);
        String password = firstNonBlank(str(conn.config().get("password")),
                uri.getUserInfo() == null || !uri.getUserInfo().contains(":") ? ""
                        : uri.getUserInfo().split(":", 2)[1]);
        boolean strict = options(conn).get("strictHostKeyChecking") instanceof Boolean b ? b
                : Boolean.parseBoolean(String.valueOf(options(conn).getOrDefault("strictHostKeyChecking", "false")));
        Session session = null;
        ChannelSftp channel = null;
        try {
            JSch jsch = new JSch();
            String knownHosts = str(options(conn).get("knownHosts"));
            if (!knownHosts.isBlank()) jsch.setKnownHosts(knownHosts);
            session = jsch.getSession(user, host, port);
            if (!password.isBlank()) session.setPassword(password);
            session.setConfig("StrictHostKeyChecking", strict ? "yes" : "no");
            session.setTimeout(8000);
            session.connect(8000);
            channel = (ChannelSftp) session.openChannel("sftp");
            channel.connect(8000);
            String remote = remotePath(uri, cfg.path("path").asText(""));
            if (node.kind().equals("sftp_read")) {
                int max = clamp(cfg.path("maxBytes").asInt(1048576), 1, MAX_REMOTE_BYTES);
                byte[] data;
                try (InputStream in = channel.get(remote)) {
                    data = in.readNBytes(max + 1);
                }
                if (data.length > max) throw new Problem(413, "FILE_TOO_LARGE");
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("fileName", Paths.get(remote).getFileName().toString());
                out.put("size", data.length);
                out.put("contentBase64", Base64.getEncoder().encodeToString(data));
                return out;
            }
            byte[] data = resolveContent(cfg, root);
            if (data.length > MAX_REMOTE_BYTES) throw new Problem(413, "FILE_TOO_LARGE");
            channel.put(new ByteArrayInputStream(data), remote, ChannelSftp.OVERWRITE);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("uploaded", true);
            out.put("path", remote);
            out.put("bytes", data.length);
            return out;
        } finally {
            if (channel != null) channel.disconnect();
            if (session != null) session.disconnect();
        }
    }

    private Map<String, Object> handleFtp(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip(node.kind(), node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        URI uri = URI.create(conn.endpoint());
        String host = uri.getHost();
        if (host == null) throw new Problem(422, "BAD_ENDPOINT");
        int port = uri.getPort() > 0 ? uri.getPort() : 21;
        String user = firstNonBlank(str(conn.config().get("username")),
                uri.getUserInfo() == null ? "" : uri.getUserInfo().split(":", 2)[0]);
        String password = firstNonBlank(str(conn.config().get("password")),
                uri.getUserInfo() == null || !uri.getUserInfo().contains(":") ? ""
                        : uri.getUserInfo().split(":", 2)[1]);
        FTPClient ftp = new FTPClient();
        try {
            ftp.setConnectTimeout(8000);
            ftp.setDefaultTimeout(8000);
            ftp.connect(host, port);
            if (!ftp.login(user, password)) throw new Problem(502, "FTP_LOGIN_FAILED");
            ftp.enterLocalPassiveMode();
            ftp.setFileType(FTP.BINARY_FILE_TYPE);
            String remote = remotePath(uri, cfg.path("path").asText(""));
            if (node.kind().equals("ftp_read")) {
                int max = clamp(cfg.path("maxBytes").asInt(1048576), 1, MAX_REMOTE_BYTES);
                try (InputStream in = ftp.retrieveFileStream(remote)) {
                    if (in == null) throw new Problem(502, "FTP_DOWNLOAD_FAILED");
                    byte[] data = in.readNBytes(max + 1);
                    if (data.length > max) throw new Problem(413, "FILE_TOO_LARGE");
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("fileName", Paths.get(remote).getFileName().toString());
                    out.put("size", data.length);
                    out.put("contentBase64", Base64.getEncoder().encodeToString(data));
                    return out;
                } finally {
                    ftp.completePendingCommand();
                }
            }
            byte[] data = resolveContent(cfg, root);
            if (data.length > MAX_REMOTE_BYTES) throw new Problem(413, "FILE_TOO_LARGE");
            if (!ftp.storeFile(remote, new ByteArrayInputStream(data)))
                throw new Problem(502, "FTP_UPLOAD_FAILED");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("uploaded", true);
            out.put("path", remote);
            out.put("bytes", data.length);
            return out;
        } finally {
            try { ftp.logout(); } catch (Exception ignored) {}
            try { ftp.disconnect(); } catch (Exception ignored) {}
        }
    }

    private Map<String, Object> handleFileTransfer(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip(node.kind(), node);
        String rawPath = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("path").asText(""), root));
        String rawUrl = cfg.hasNonNull("url")
                ? String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("url").asText(), root)) : "";
        String url = !rawUrl.isBlank() ? rawUrl
                : joinUrl(connection(cfg.path("connectionId").asText("")).endpoint(), rawPath);
        int max = clamp(cfg.path("maxBytes").asInt(1048576), 1, 5 * 1024 * 1024);
        if (node.kind().equals("file_download")) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15)).GET().build();
            HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new Problem(502, "HTTP_ERROR", "HTTP " + response.statusCode());
            byte[] data;
            try (InputStream in = response.body()) {
                data = in.readNBytes(max + 1);
            }
            if (data.length > max) throw new Problem(413, "FILE_TOO_LARGE");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", response.statusCode());
            out.put("size", data.length);
            out.put("contentBase64", Base64.getEncoder().encodeToString(data));
            String path = URI.create(url).getPath();
            out.put("fileName", path == null || path.isBlank() ? "download.bin" : Paths.get(path).getFileName().toString());
            return out;
        }
        byte[] data = resolveContent(cfg, root);
        if (data.length > max) throw new Problem(413, "FILE_TOO_LARGE");
        String method = cfg.path("method").asText("PUT").toUpperCase(Locale.ROOT);
        String contentType = cfg.path("contentType").asText("application/octet-stream");
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", contentType)
                .method(method, HttpRequest.BodyPublishers.ofByteArray(data)).build();
        HttpResponse<byte[]> response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 202) throw new Problem(409, "DOWNSTREAM_PENDING");
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new Problem(502, "HTTP_ERROR", "HTTP " + response.statusCode());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", response.statusCode());
        out.put("bytes", data.length);
        out.put("response", parseBody(targetString(response.body())));
        return out;
    }

    private Map<String, Object> handleKafka(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("kafka_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        String servers = conn.endpoint().replaceFirst("^kafka://", "").replaceFirst("/.*$", "");
        String topic = cfg.path("topic").asText();
        String key = cfg.hasNonNull("key") ? String.valueOf(ExprEvaluator.resolveTemplate(cfg.get("key").asText(), root)) : null;
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, servers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "8000");
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "10000");
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, "8000");
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(props)) {
            var metadata = producer.send(new ProducerRecord<>(topic, key, payload)).get(10, TimeUnit.SECONDS);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("topic", topic);
            out.put("partition", metadata.partition());
            out.put("offset", metadata.offset());
            return out;
        }
    }

    private Map<String, Object> handleRabbit(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("rabbitmq_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        URI uri = URI.create(conn.endpoint());
        com.rabbitmq.client.ConnectionFactory factory = new com.rabbitmq.client.ConnectionFactory();
        factory.setHost(uri.getHost());
        if (uri.getPort() > 0) factory.setPort(uri.getPort());
        String vhost = uri.getPath() == null || uri.getPath().isBlank() ? "/" : uri.getPath();
        factory.setVirtualHost(vhost.startsWith("/") ? vhost.substring(1) : vhost);
        if (vhost.equals("/")) factory.setVirtualHost("/");
        String user = conn.config().get("username") == null ? null : String.valueOf(conn.config().get("username"));
        String pass = conn.config().get("password") == null ? null : String.valueOf(conn.config().get("password"));
        if (user != null) factory.setUsername(user);
        if (pass != null) factory.setPassword(pass);
        factory.setConnectionTimeout(8000);
        String exchange = cfg.path("exchange").asText("");
        String routingKey = cfg.path("routingKey").asText("");
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        try (com.rabbitmq.client.Connection c = factory.newConnection();
             com.rabbitmq.client.Channel channel = c.createChannel()) {
            channel.confirmSelect();
            var props = new com.rabbitmq.client.AMQP.BasicProperties.Builder()
                    .contentType("application/json").deliveryMode(2).build();
            channel.basicPublish(exchange, routingKey, props, payload.getBytes(StandardCharsets.UTF_8));
            channel.waitForConfirmsOrDie(8000);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("published", true);
            out.put("exchange", exchange);
            out.put("routingKey", routingKey);
            return out;
        }
    }

    private Map<String, Object> handleRocket(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("rocketmq_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        String namesrv = conn.endpoint().replaceFirst("^rocketmq://", "");
        String group = cfg.path("producerGroup").asText("provid-mcp");
        String topic = cfg.path("topic").asText();
        String tag = cfg.path("tag").asText("");
        String key = cfg.path("key").asText("");
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        DefaultMQProducer producer = new DefaultMQProducer(group);
        producer.setNamesrvAddr(namesrv);
        producer.setSendMsgTimeout(8000);
        try {
            producer.start();
            SendResult result = producer.send(new org.apache.rocketmq.common.message.Message(topic, tag, key, payload.getBytes(StandardCharsets.UTF_8)));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("msgId", result.getMsgId());
            out.put("sendStatus", result.getSendStatus() == null ? "" : result.getSendStatus().name());
            return out;
        } finally {
            producer.shutdown();
        }
    }

    private Map<String, Object> handleMqtt(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("mqtt_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        String broker = conn.endpoint();
        String clientId = "provid-" + Crypto.randomToken(8).replaceAll("[^A-Za-z0-9]", "");
        String topic = cfg.path("topic").asText();
        int qos = clamp(cfg.path("qos").asInt(1), 0, 2);
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        MqttClient client = new MqttClient(broker, clientId, new MemoryPersistence());
        try {
            MqttConnectOptions opts = new MqttConnectOptions();
            opts.setCleanSession(true);
            opts.setConnectionTimeout(8);
            opts.setAutomaticReconnect(false);
            String user = str(conn.config().get("username"));
            String pass = str(conn.config().get("password"));
            if (!user.isBlank()) opts.setUserName(user);
            if (!pass.isBlank()) opts.setPassword(pass.toCharArray());
            client.setTimeToWait(8000);
            client.connect(opts);
            MqttMessage message = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            message.setQos(qos);
            client.publish(topic, message);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("published", true);
            out.put("topic", topic);
            out.put("qos", qos);
            return out;
        } finally {
            try { if (client.isConnected()) client.disconnect(); } catch (Exception ignored) {}
            try { client.close(); } catch (Exception ignored) {}
        }
    }

    private Map<String, Object> handleJms(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip("jms_send", node);
        ConnectionRecord conn = connection(cfg.path("connectionId").asText(""));
        Hashtable<String, Object> env = new Hashtable<>();
        for (var e : options(conn).entrySet()) {
            if (e.getKey().startsWith("jndi.") || e.getKey().startsWith("java.naming.")) env.put(e.getKey(), e.getValue());
        }
        String factoryName = str(options(conn).getOrDefault("connectionFactory", "ConnectionFactory"));
        String destinationName = cfg.path("destination").asText();
        String destinationType = cfg.path("destinationType").asText("queue");
        String payload = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("payload").asText(""), root));
        var ctx = new InitialContext(env);
        try {
            Object cf = ctx.lookup(factoryName);
            if (!(cf instanceof ConnectionFactory factory))
                throw new Problem(502, "JMS_CONFIG_ERROR", "JNDI connectionFactory 不是 JMS ConnectionFactory");
            String user = str(conn.config().get("username"));
            String pass = str(conn.config().get("password"));
            try (JMSContext jms = user.isBlank() ? factory.createContext() : factory.createContext(user, pass)) {
                if ("topic".equals(destinationType)) {
                    jms.createProducer().send(jms.createTopic(destinationName), payload);
                } else {
                    jms.createProducer().send(jms.createQueue(destinationName), payload);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sent", true);
            out.put("destination", destinationName);
            out.put("destinationType", destinationType);
            return out;
        } catch (Problem p) {
            throw p;
        } catch (Exception e) {
            throw new Problem(502, "JMS_SEND_FAILED", "JMS 发送失败: " + truncate(String.valueOf(e.getMessage()), 200));
        } finally {
            try { ctx.close(); } catch (Exception ignored) {}
        }
    }

    private Map<String, Object> handlePlugin(NodeDef node, JsonNode cfg, Map<String, Object> root, boolean dryRun) throws Exception {
        if (dryRun) return dryRunSkip(node.kind(), node);
        String connectionId = cfg.path("connectionId").asText("");
        ConnectionRecord conn = connection(connectionId);
        ConnectorPlugin.PluginContext ctx = new ConnectorPlugin.PluginContext(
                conn.kind(), conn.endpoint(), conn.config(), cfg, root, false, json);
        return plugins.invoke(node.kind(), ctx);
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
            if (command.sql().toLowerCase(Locale.ROOT).startsWith("select"))
                throw new Problem(422, "UNCONFIRMED_COMPENSATION");
            return jdbcExecute(conn, command, root, cfg.path("expectedRows").asInt(1));
        }
        String cid = cfg.path("connectionId").asText("");
        if (!cid.isBlank()) {
            ConnectionRecord conn = connection(cid);
            if (Set.of("http", "webhook").contains(conn.kind()) && cfg.has("bodyJson") && cfg.hasNonNull("path")) {
                String method = cfg.path("method").asText("POST").toUpperCase(Locale.ROOT);
                String path = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("path").asText(""), root));
                String url = joinUrl(conn.endpoint(), path);
                Object body = ExprEvaluator.resolveTemplate(json.convertValue(cfg.get("bodyJson"), Object.class), root);
                return httpCall(root, method, url, Map.of(), body, "application/json", 12000);
            }
        }
        throw new Problem(409, "UNCONFIRMED_COMPENSATION");
    }

    /* ---------------- shared helpers ---------------- */

    private Map<String, Object> httpCall(Map<String, Object> root, String method, String url,
                                         Map<String, String> headers, Object body, String contentType, int timeoutMs) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(clamp(timeoutMs, 100, 30000)));
        for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
        String operationId = (String) root.get("operationId");
        if (operationId != null) b.setHeader("Idempotency-Key", operationId);
        if (body != null) {
            String payload = body instanceof String s ? s : json.writeValueAsString(body);
            if (contentType != null && !contentType.isBlank()) b.header("Content-Type", contentType);
            b.method(method, HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() == 202) throw new Problem(409, "DOWNSTREAM_PENDING");
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new Problem(502, "HTTP_ERROR", "HTTP " + resp.statusCode() + ": " + truncate(resp.body(), 300));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", resp.statusCode());
        Object parsed = parseBody(resp.body());
        if (parsed instanceof Map<?, ?> bodyMap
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

    private byte[] resolveContent(JsonNode cfg, Map<String, Object> root) throws Exception {
        String b64 = cfg.path("contentBase64").asText("");
        String encoding = cfg.path("encoding").asText("text");
        if (!b64.isBlank()) {
            String resolved = String.valueOf(ExprEvaluator.resolveTemplate(b64, root));
            try {
                return Base64.getDecoder().decode(resolved);
            } catch (IllegalArgumentException e) {
                throw new Problem(422, "INVALID_CONTENT", "contentBase64 不是合法 Base64");
            }
        }
        if ("base64".equalsIgnoreCase(encoding)) {
            String content = String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("content").asText(""), root));
            try {
                return Base64.getDecoder().decode(content);
            } catch (IllegalArgumentException e) {
                throw new Problem(422, "INVALID_CONTENT", "content 不是合法 Base64");
            }
        }
        return String.valueOf(ExprEvaluator.resolveTemplate(cfg.path("content").asText(""), root))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String remotePath(URI endpoint, String path) {
        String p = path == null ? "" : path.trim();
        if (p.isBlank() || p.contains("..") || p.indexOf('\0') >= 0 || p.startsWith("~"))
            throw new Problem(422, "INVALID_REMOTE_PATH");
        String base = endpoint.getPath() == null ? "" : endpoint.getPath();
        if (p.startsWith("/")) return p;
        if (base.isBlank() || base.equals("/")) return "/" + p;
        String prefix = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return prefix + "/" + p;
    }

    private static Map<String, Object> options(ConnectionRecord conn) {
        Object opts = conn.config().get("options");
        if (!(opts instanceof Map<?, ?> m)) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        for (var e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b == null ? "" : b);
    }

    private String targetString(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> dryRunSkip(String kind, NodeDef node) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dryRun", true);
        out.put("skipped", true);
        out.put("kind", kind);
        out.put("node", node.label());
        out.put("note", "外部调用已在 Dry-Run 预演中跳过");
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
        if (path.startsWith("//") || URI.create(path).isAbsolute()) throw new Problem(422, "RELATIVE_PATH_REQUIRED");
        if (path.contains("..") || path.indexOf('\0') >= 0 || path.indexOf('\n') >= 0)
            throw new Problem(422, "RELATIVE_PATH_REQUIRED");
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object raw) {
        if (raw instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (var e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw != null) out.put("value", raw);
        return out;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public static String jsonToXml(String rootTag, Object data) {
        StringBuilder sb = new StringBuilder();
        appendXml(sb, safeTag(rootTag), data);
        return sb.toString();
    }

    private static void appendXml(StringBuilder sb, String tag, Object value) {
        sb.append('<').append(tag).append('>');
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) appendXml(sb, safeTag(String.valueOf(e.getKey())), e.getValue());
        } else if (value instanceof List<?> list) {
            for (Object item : list) appendXml(sb, "item", item);
        } else {
            sb.append(escapeXml(value == null ? "" : String.valueOf(value)));
        }
        sb.append("</").append(tag).append('>');
    }

    private static String innerXml(Map<String, Object> data) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : data.entrySet()) appendXml(sb, safeTag(e.getKey()), e.getValue());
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
            if (list.item(i) instanceof Element e) children.add(e);
        }
        if (children.isEmpty()) return el.getTextContent().trim();
        Map<String, Object> map = new LinkedHashMap<>();
        for (Element c : children) {
            Object value = elementValue(c);
            if (map.containsKey(c.getTagName())) {
                Object existing = map.get(c.getTagName());
                List<Object> arr;
                if (existing instanceof List<?> l) arr = new ArrayList<>(l);
                else {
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

    private static String XML_TAG(String raw) {
        return safeTag(raw);
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
