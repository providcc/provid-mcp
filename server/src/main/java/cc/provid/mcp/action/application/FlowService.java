package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.action.core.FlowPolicy;
import cc.provid.mcp.action.core.NodeCatalog;
import cc.provid.mcp.action.core.NodeSpec;
import cc.provid.mcp.action.core.Dsl.NodeDef;
import cc.provid.mcp.action.infra.ConnectorPluginRegistry;
import cc.provid.mcp.platform.Caller;
import cc.provid.mcp.platform.TokenService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import cc.provid.mcp.action.core.Dsl;
import cc.provid.mcp.action.core.ExprEvaluator;
import cc.provid.mcp.action.core.FlowTemplates;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.action.infra.FlowEngine;
import cc.provid.mcp.action.infra.FlowEngine.PendingApproval;
import cc.provid.mcp.action.infra.FlowEngine.RunResult;
import cc.provid.mcp.action.infra.FlowEngine.Step;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class FlowService {
    private static final Pattern TOOL_NAME = Pattern.compile("^[a-z][a-z0-9_]*$");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final FlowEngine engine;

    private final TokenService tokens;
    private final SourceVerifier sources;
    private final TransactionTemplate tx;
    private final SubflowResolver subflows;
    private final ConnectorPluginRegistry plugins;
    private final String publicUrl;

    public FlowService(JdbcTemplate jdbc, ObjectMapper json, FlowEngine engine,
                       TokenService tokens, SourceVerifier sources, TransactionTemplate tx,
                       SubflowResolver subflows, ConnectorPluginRegistry plugins,
                       @Value("${provid-mcp.public-url:http://localhost:8080}") String publicUrl) {
        this.tokens = tokens;
        this.sources = sources;
        this.tx = tx;
        this.subflows = subflows;
        this.plugins = plugins;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        this.jdbc = jdbc;
        this.json = json;
        this.engine = engine;
    }

    public record FlowRecord(
            String id,
            String name,
            String description,
            String status,
            JsonNode dsl,
            boolean mcpEnabled,
            String toolName,
            String riskTier,
            boolean dryRunSupported,
            String idempotencyKeyExpr,
            String createdAt,
            String updatedAt) {}

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        if (o instanceof Boolean b) return b;
        return o != null && ("true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o)));
    }

    private FlowRecord map(ResultSet rs, int rowNum) throws SQLException {
        JsonNode dsl;
        try {
            dsl = json.readTree(rs.getString("dsl_json"));
        } catch (Exception e) {
            dsl = json.createObjectNode();
        }
        return new FlowRecord(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("status"),
                dsl,
                rs.getInt("mcp_enabled") != 0,
                rs.getString("tool_name"),
                rs.getString("risk_tier"),
                rs.getInt("dry_run_supported") != 0,
                rs.getString("idempotency_key_expr"),
                rs.getString("created_at"),
                rs.getString("updated_at"));
    }

    public FlowRecord requireFlow(String id) {
        List<FlowRecord> rows = jdbc.query("SELECT * FROM flows WHERE id = ?", this::map, id);
        return rows.stream().findFirst()
                .orElseThrow(() -> new Problem(404, "FLOW_NOT_FOUND", "Flow 不存在: " + id));
    }

    public boolean hasFlow(String id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM flows WHERE id = ?", Integer.class, id);
        return n != null && n > 0;
    }

    public int countFlows() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM flows", Integer.class);
        return n == null ? 0 : n;
    }

    private String toolNameFromDsl(JsonNode dsl, String flowId) {
        String t = Dsl.toolName(dsl, "");
        if (t != null && !t.isBlank()) return t;
        return "act_" + flowId.replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", "").toLowerCase();
    }

    private void insertFlowRow(String id, String name, String description, String status, JsonNode dsl, String createdAt, String updatedAt) {
        mcpDefinition(dsl);
        String err = Dsl.validate(dsl);
        if (err != null) throw new Problem(422, "INVALID_DSL", err);
        String toolName = toolNameFromDsl(dsl, id);
        String riskTier = Dsl.riskTier(dsl, "guarded_write");
        jdbc.update(
                "INSERT INTO flows (id, name, description, status, dsl_json, mcp_enabled, tool_name, risk_tier, dry_run_supported, idempotency_key_expr, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                id, name, description == null ? "" : description, status, writeJson(dsl),
                Dsl.mcpEnabled(dsl) ? 1 : 0, toolName, riskTier, Dsl.dryRunSupported(dsl) ? 1 : 0,
                Dsl.idempotencyKeyExpr(dsl),
                createdAt, updatedAt);
    }

    // Retire legacy publication fields without rewriting existing versioned plans on startup.
    private static JsonNode mcpDefinition(JsonNode dsl) {
        if (dsl.path("exposure") instanceof ObjectNode exposure) {
            exposure.remove("rest");
            if (exposure.path("mcp") instanceof ObjectNode mcp) mcp.remove("chatgptActionEnabled");
        }
        return dsl;
    }

    private void updateFlowRow(String id, JsonNode dsl, String status) {
        mcpDefinition(dsl);
        String err = Dsl.validate(dsl);
        if (err != null) throw new Problem(422, "INVALID_DSL", err);
        String toolName = toolNameFromDsl(dsl, id);
        if (!Set.of("PUBLISHED","DRAFT").contains(status)) throw new Problem(422,"BAD_STATUS");
        jdbc.update("DELETE FROM published_versions WHERE flow_id=?",id);
        if ("PUBLISHED".equals(status)) {
            FlowPolicy.validate(dsl,Dsl.riskTier(dsl,"guarded_write"));
            validatePluginNodes(dsl);
            var publishedConnections = new java.util.TreeMap<>(engine.snapshot(dsl));
            collectSubflows(id, dsl, publishedConnections, new java.util.TreeMap<>(), new HashSet<>(), 0);
            if (dsl.has("dataSource")) {
                var config = dsl.get("dataSource");
                for (String k: List.of("service","dataset","field","inputField"))
                    if (!config.path(k).isTextual() || config.path(k).asText().isBlank())
                        throw new Problem(422,"INVALID_DATA_SOURCE");
                if (!Dsl.dryRunSupported(dsl) || !Dsl.inputSchema(json,dsl).path("properties").has(config.get("inputField").asText()))
                    throw new Problem(422,"INVALID_SOURCE_SCHEMA");
            }
            if (!TOOL_NAME.matcher(toolName).matches()) throw new Problem(422,"BAD_TOOL_NAME");
            int published = jdbc.update("""
                    INSERT INTO published_versions(flow_id,revision,tool_name) VALUES(?,?,?)
                    ON CONFLICT DO NOTHING
                    """, id, UUID.randomUUID().toString(), toolName);
            if (published != 1) throw new Problem(409, "ACTION_CONFLICT");
        }
        jdbc.update(
                "UPDATE flows SET name=?, description=?, status=?, dsl_json=?, mcp_enabled=?, tool_name=?, risk_tier=?, dry_run_supported=?, idempotency_key_expr=?, updated_at=? WHERE id=?",
                dsl.path("name").asText(), dsl.path("description").asText(""), status, writeJson(dsl),
                Dsl.mcpEnabled(dsl) ? 1 : 0, toolName, Dsl.riskTier(dsl, "guarded_write"),
                Dsl.dryRunSupported(dsl) ? 1 : 0, Dsl.idempotencyKeyExpr(dsl),
                now(), id);
    }

    private Map<String, Object> publicFlow(FlowRecord f, Map<String, Object> stats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.id());
        m.put("name", f.name());
        m.put("description", f.description());
        m.put("status", f.status());
        m.put("dsl", mcpDefinition(f.dsl().deepCopy()));
        m.put("mcpEnabled", f.mcpEnabled());
        m.put("toolName", f.toolName());
        m.put("riskTier", f.riskTier());
        m.put("dryRunSupported", f.dryRunSupported());
        m.put("idempotencyKeyExpr", f.idempotencyKeyExpr());
        m.put("createdAt", f.createdAt());
        m.put("updatedAt", f.updatedAt());
        if (stats != null) {
            m.put("calls", stats.getOrDefault("calls", 0));
            m.put("lastUsedAt", stats.get("lastUsedAt"));
        }
        return m;
    }

    private Map<String, Map<String, Object>> mcpStats() {
        Map<String, Map<String, Object>> stats = new LinkedHashMap<>();
        jdbc.query("SELECT flow_id, COUNT(*) AS calls, MAX(created_at) AS last_used FROM executions WHERE trigger_source LIKE 'MCP%' AND dry_run = 0 GROUP BY flow_id", rs -> {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("calls", rs.getInt("calls"));
            s.put("lastUsedAt", rs.getString("last_used"));
            stats.put(rs.getString("flow_id"), s);
        });
        return stats;
    }

    public List<Map<String, Object>> listFlows() {
        Map<String, Map<String, Object>> stats = mcpStats();
        List<Map<String, Object>> out = new ArrayList<>();
        for (FlowRecord f : jdbc.query("SELECT * FROM flows ORDER BY updated_at DESC", this::map)) {
            out.add(publicFlow(f, stats.get(f.id())));
        }
        return out;
    }

    public Map<String, Object> getFlow(String id) {
        return publicFlow(requireFlow(id), mcpStats().get(id));
    }

    public List<FlowRecord> mcpEnabledFlows() {
        return jdbc.query("SELECT * FROM flows WHERE status='PUBLISHED' AND mcp_enabled = 1 ORDER BY updated_at DESC", this::map);
    }

    public FlowRecord requireMcpFlowByToolName(String toolName) {
        List<FlowRecord> rows = jdbc.query("SELECT * FROM flows WHERE status='PUBLISHED' AND tool_name = ? AND mcp_enabled = 1", this::map, toolName);
        return rows.stream().findFirst()
                .orElseThrow(() -> new Problem(404, "ACTION_NOT_FOUND", "Action 不存在或未暴露为 MCP Tool: " + toolName));
    }

    @Transactional
    public Map<String, Object> createFlow(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        if (name.length() < 2 || name.length() > 80) {
            throw new Problem(400, "BAD_NAME", "Flow 名称需为 2–80 个字符");
        }
        String description = str(body.get("description")).trim();
        String template = str(body.getOrDefault("template", "blank")).trim();
        boolean mcpEnabled = body.containsKey("mcpEnabled") ? bool(body.get("mcpEnabled")) : "action-write".equals(template);
        String riskTier = str(body.get("riskTier")).trim();
        if (riskTier.isBlank()) riskTier = "guarded_write";
        if (!List.of("safe_write", "guarded_write", "high_risk").contains(riskTier)) {
            throw new Problem(400, "BAD_RISK_TIER", "未知风险等级: " + riskTier);
        }
        String id = "flow_" + Crypto.randomToken(16).replace("-", "").replace("_", "").toLowerCase();
        JsonNode dsl = FlowTemplates.build(json, template, id, name, description, mcpEnabled, riskTier);
        String now = now();
        insertFlowRow(id, name, description, "DRAFT", dsl, now, now);
        return getFlow(id);
    }

    @Transactional
    public Map<String, Object> updateFlow(String id, Map<String, Object> body) {
        FlowRecord existing = requireFlow(id);
        JsonNode dsl = body.containsKey("dsl") ? json.valueToTree(body.get("dsl")) : existing.dsl().deepCopy();
        if (!dsl.isObject()) throw new Problem(422, "INVALID_DSL", "dsl 必须是 JSON 对象");
        ObjectNode obj = (ObjectNode) dsl;
        if (body.get("name") != null) obj.put("name", str(body.get("name")).trim());
        if (body.get("description") != null) obj.put("description", str(body.get("description")).trim());
        String status = body.get("status") != null ? str(body.get("status")) : "DRAFT";
        updateFlowRow(id, obj, status);
        return getFlow(id);
    }

    @Transactional
    public Map<String, Object> patchMcp(String id, Map<String, Object> body) {
        FlowRecord existing = requireFlow(id);
        ObjectNode dsl = existing.dsl().deepCopy();
        ObjectNode exposure = ensureObject(dsl, "exposure");
        ObjectNode mcp = ensureObject(exposure, "mcp");

        if (body.containsKey("enabled")) mcp.put("enabled", bool(body.get("enabled")));
        else if (!mcp.has("enabled")) mcp.put("enabled", existing.mcpEnabled());
        if (body.containsKey("riskTier")) {
            String tier = str(body.get("riskTier"));
            if (!List.of("safe_write", "guarded_write", "high_risk").contains(tier)) {
                throw new Problem(400, "BAD_RISK_TIER", "未知风险等级: " + tier);
            }
            mcp.put("riskTier", tier);
        }
        if (body.containsKey("dryRunSupported")) mcp.put("dryRunSupported", bool(body.get("dryRunSupported")));
        if (body.containsKey("idempotencyKeyExpr")) mcp.put("idempotencyKeyExpr", str(body.get("idempotencyKeyExpr")));
        if (body.containsKey("description")) mcp.put("description", str(body.get("description")));
        if (body.containsKey("toolName") && !str(body.get("toolName")).isBlank()) {
            String tn = str(body.get("toolName")).trim();
            if (!TOOL_NAME.matcher(tn).matches()) {
                throw new Problem(400, "BAD_TOOL_NAME", "toolName 必须为 snake_case（小写字母开头，仅含 a-z0-9_）");
            }
            mcp.put("toolName", tn);
        }
        if (!mcp.hasNonNull("toolName") || mcp.get("toolName").asText().isBlank()) {
            mcp.put("toolName", toolNameFromDsl(dsl, id));
        }
        if (!mcp.has("description")) {
            mcp.put("description", dsl.path("description").asText(existing.description()));
        }
        if (!mcp.has("riskTier")) mcp.put("riskTier", existing.riskTier());
        if (!mcp.has("dryRunSupported")) mcp.put("dryRunSupported", true);
        if (!mcp.has("auth")) mcp.put("auth", "bearer");
        updateFlowRow(id, dsl, "DRAFT");
        return getFlow(id);
    }

    private ObjectNode ensureObject(ObjectNode parent, String field) {
        JsonNode node = parent.get(field);
        if (node instanceof ObjectNode obj) return obj;
        ObjectNode obj = json.createObjectNode();
        parent.set(field, obj);
        return obj;
    }

    @Transactional
    public void deleteFlow(String id) {
        jdbc.update("DELETE FROM published_versions WHERE flow_id=?",id);
        jdbc.update("DELETE FROM flows WHERE id = ?", id);
    }

    /* ------------------------------------------------------------------ */
    /* Execution                                                           */
    /* ------------------------------------------------------------------ */

    private record Plan(FlowRecord flow, String version, Map<String,cc.provid.mcp.action.infra.ConnectionRepository.ConnectionRecord> connections) {}
    private record Guard(String id, String flowId, String subject, String keyId,
                         String operation, String version, String hash, String trace) {}

    private Guard guard(String execId) {
        var rows = jdbc.query("SELECT * FROM execution_guard WHERE execution_id=?", (r,i) ->
                new Guard(execId, r.getString("flow_id"), r.getString("subject"), r.getString("key_id"),
                        r.getString("operation_id"), r.getString("revision"),r.getString("input_hash"),
                        r.getString("trace_id")),execId);
        if (rows.isEmpty()) throw new Problem(409,"LEGACY_EXECUTION_REVIEW_REQUIRED");
        return rows.getFirst();
    }

    private String digest(Object data) {
        try {
            return Crypto.sha256Hex(json.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsString(data));
        } catch (Exception e) { throw new Problem(422,"INVALID_INPUT"); }
    }

    private Plan plan(FlowRecord f, boolean dry) {
        FlowPolicy.validate(f.dsl(),f.riskTier());
        var connections = new java.util.TreeMap<>(engine.snapshot(f.dsl()));
        var revisions = new java.util.TreeMap<String,String>();
        collectSubflows(f.id(), f.dsl(), connections, revisions, new HashSet<>(), 0);
        var versions = jdbc.queryForList("SELECT revision FROM published_versions WHERE flow_id=?",String.class,f.id());
        if (!dry && (!"PUBLISHED".equals(f.status()) || versions.isEmpty())) throw new Problem(409,"UNPUBLISHED");
        return new Plan(f,digest(List.of(versions,f.dsl(),connections,revisions)),connections);
    }

    private void validatePluginNodes(JsonNode dsl) {
        for (NodeDef n : Dsl.nodes(dsl)) {
            NodeSpec spec = NodeCatalog.require(n.kind());
            if (spec.debugOnly())
                throw new Problem(422, "DEBUG_NODE_NOT_PUBLISHABLE", "调试节点不能发布: " + n.kind());
            if (spec.requiresPlugin() && !plugins.available(n.kind()))
                throw new Problem(422, "CONNECTOR_PLUGIN_REQUIRED",
                        "节点 " + n.kind() + " 需要安装连接器插件");
        }
    }

    private void collectSubflows(String parentFlowId, JsonNode dsl,
                                 java.util.Map<String, cc.provid.mcp.action.infra.ConnectionRepository.ConnectionRecord> connections,
                                 java.util.Map<String,String> revisions, Set<String> stack, int depth) {
        for (NodeDef n : Dsl.nodes(dsl)) {
            if (!"sub_process".equals(n.kind())) continue;
            String target = n.config() == null ? "" : n.config().path("flowId").asText("");
            if (target.isBlank()) throw new Problem(422, "INVALID_SUBFLOW", "子流程节点缺少 flowId");
            if (target.equals(parentFlowId) || stack.contains(target))
                throw new Problem(422, "SUBFLOW_CYCLE", "子流程存在循环调用: " + target);
            if (depth >= 2) throw new Problem(422, "SUBFLOW_DEPTH_EXCEEDED", "子流程嵌套超过最大深度");
            SubflowResolver.Resolved resolved = subflows.resolve(target);
            FlowPolicy.validate(resolved.dsl(), resolved.riskTier());
            validatePluginNodes(resolved.dsl());
            rejectSubflowNodes(resolved.dsl());
            revisions.put(target, resolved.revision());
            for (var e : engine.snapshot(resolved.dsl()).entrySet()) {
                var existing = connections.get(e.getKey());
                if (existing != null && !existing.equals(e.getValue()))
                    throw new Problem(422, "SUBFLOW_CONNECTION_CONFLICT", "子流程连接配置冲突: " + e.getKey());
                connections.put(e.getKey(), e.getValue());
            }
            stack.add(target);
            try {
                collectSubflows(target, resolved.dsl(), connections, revisions, stack, depth + 1);
            } finally {
                stack.remove(target);
            }
        }
    }

    private static void rejectSubflowNodes(JsonNode dsl) {
        for (NodeDef n : Dsl.nodes(dsl)) {
            if (Set.of("approval", "async_queue", "async_callback", "compensate").contains(n.kind())
                    || NodeCatalog.isDebugOnly(n.kind()))
                throw new Problem(422, "SUBPROCESS_UNSUPPORTED",
                        "子流程不能包含审批、异步等待、补偿或调试节点: " + n.kind());
        }
    }

    private void recheck(Guard g, Map<String,Object> input) {
        if (!g.keyId().equals("console")) {
            var caller = tokens.caller(g.keyId());
            caller.require(g.flowId(),"execute");
            if (!caller.subject().equals(g.subject())) throw new Problem(403,"SUBJECT_CHANGED");
        }
        var current = plan(requireFlow(g.flowId()),false);
        if (!g.version().equals(current.version()) || !g.hash().equals(digest(input)))
            throw new Problem(409,"PLAN_CHANGED");
        sources.check(current.flow().dsl(),g.subject(),input);
    }

    private FlowEngine executor(Plan plan, Guard g, Map<String,Object> input) {
        return engine.scoped(plan.connections(), new FlowEngine.Effects() {
            public void before(String node) {
                recheck(g, input);
                jdbc.update("INSERT INTO effect_log(execution_id,node_id,state) VALUES(?,?,'STARTED')", g.id(), node);
            }
            public void confirmed(String node) {
                jdbc.update("UPDATE effect_log SET state='CONFIRMED' WHERE execution_id=? AND node_id=?", g.id(), node);
            }
            public String operation() { return digest(List.of(g.subject(), g.flowId(), g.operation())); }
            public FlowEngine.WaitTicket wait(String nodeId, String kind, int ttlSec) {
                String token = "cb_" + Crypto.randomToken(27);
                String hash = Crypto.sha256Hex(token);
                int ttl = Math.max(10, Math.min(86400, ttlSec));
                long expires = Instant.now().getEpochSecond() + ttl;
                jdbc.update("""
                        INSERT INTO async_waits(token_hash,execution_id,flow_id,node_id,kind,status,expires,created_at)
                        VALUES(?,?,?,?,?,'PENDING',?,?)
                        """, hash, g.id(), g.flowId(), nodeId, kind, expires, now());
                return new FlowEngine.WaitTicket(token, expires, publicUrl + "/api/action/callbacks/" + token);
            }
        }, g.subject());
    }

    public Map<String,Object> run(String id,Map<String,Object> input,boolean dry,
                                  String channel,String idem,String requester) {
        return runAuthorized(requireFlow(id),input,dry,channel,idem,null);
    }

    public Map<String,Object> runAuthorized(FlowRecord flow,Map<String,Object> input,boolean dry,
                                            String channel,String idem,Caller caller) {
        if (caller != null) caller.require(flow.id(),dry ? "preview" : "execute");
        if (!flow.equals(requireFlow(flow.id()))) throw new Problem(409,"PLAN_CHANGED");
        var plan = plan(flow,dry);
        if (caller == null && flow.dsl().has("dataSource")) throw new Problem(403,"SUBJECT_KEY_REQUIRED");
        if (!cc.provid.mcp.action.core.InputValidator.validate(Dsl.inputSchema(json,flow.dsl()),input).isEmpty())
            throw new Problem(422,"INVALID_INPUT");
        String subject = caller == null ? "@console" : caller.subject();
        String keyId = caller == null ? "console" : caller.keyId();
        String exec = "ex_"+Crypto.randomToken(18);
        String operation = dry ? exec : str(idem).trim();
        if (!dry && operation.isBlank() && !str(flow.idempotencyKeyExpr()).isBlank()) {
            Object evaluated = ExprEvaluator.evaluate(flow.idempotencyKeyExpr(),Map.of("input",input,"steps",Map.of()));
            if (evaluated instanceof String || evaluated instanceof Number) operation = evaluated.toString().trim();
        }
        if (operation.isBlank() || operation.length()>256) throw new Problem(422,"IDEMPOTENCY_KEY_REQUIRED");
        if (!dry && jdbc.queryForObject("SELECT count(*) FROM idempotency_keys WHERE flow_id=? AND idem_key=?",
                Integer.class,flow.id(),operation)>0) throw new Problem(409,"LEGACY_OPERATION_REVIEW_REQUIRED");
        var g = new Guard(exec,flow.id(),subject,keyId,operation,plan.version(),digest(input),
                flow.dsl().has("dataSource") ? str(input.get("sourceRequestId")) : exec);
        var previous = prior(g,caller);
        if (previous!=null) return previous;
        if (!dry && flow.dsl().has("dataSource")) {
            var previews = jdbc.queryForList("""
                    SELECT e.id FROM executions e JOIN execution_guard g ON e.id=g.execution_id
                    WHERE g.key_id=? AND g.flow_id=? AND g.input_hash=? AND g.revision=?
                    AND e.dry_run=1 AND e.status='SUCCESS' AND e.created_at>=? LIMIT 1
                    """,String.class,keyId,flow.id(),g.hash(),plan.version(),
                    Instant.now().minusSeconds(300).truncatedTo(ChronoUnit.SECONDS).toString());
            if (previews.isEmpty()) throw new Problem(409,"PREVIEW_REQUIRED");
        }
        sources.check(flow.dsl(),subject,input);
        boolean claimed = Boolean.TRUE.equals(tx.execute(t -> {
            int changed = jdbc.update("""
                    INSERT INTO execution_guard(execution_id,flow_id,subject,key_id,operation_id,revision,input_hash,trace_id)
                    VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(flow_id,subject,operation_id) DO NOTHING
                    """, g.id(),g.flowId(),g.subject(),g.keyId(),g.operation(),g.version(),g.hash(),g.trace());
            if (changed!=1) return false;
            jdbc.update("""
                    INSERT INTO executions(id,flow_id,flow_name,trigger_source,status,dry_run,idempotency_key,input_json,steps_json,created_at)
                    VALUES(?,?,?,?,'RUNNING',?,?,?,'[]',?)
                    """, exec,flow.id(),flow.name(),channel,dry ? 1 : 0,dry ? null : g.operation(),writeJson(input),now());
            return true;
        }));
        if (!claimed) {
            var replay = prior(g,caller);
            if (replay!=null) return replay;
            throw new Problem(409,"DUPLICATE_REQUEST");
        }
        var result = executor(plan,g,input).run(flow.dsl(),input,dry,flow.riskTier());
        return finish(plan,g,result,channel,dry,0,null,null);
    }

    private Map<String,Object> prior(Guard g, Caller caller) {
        var ids = jdbc.queryForList("SELECT execution_id FROM execution_guard WHERE flow_id=? AND subject=? AND operation_id=?",
                String.class,g.flowId(),g.subject(),g.operation());
        if (ids.isEmpty()) return null;
        var old = guard(ids.getFirst());
        if (!old.hash().equals(g.hash()) || !old.version().equals(g.version()))
            throw new Problem(409,"IDEMPOTENCY_CONFLICT");
        var view = caller==null ? executionView(old.id()) : ownedExecution(caller,old.id());
        view.put("idempotentReplay",true);
        return view;
    }

    private Map<String,Object> finish(Plan plan,Guard g,RunResult result,String channel,boolean dry,
                                      long elapsed,String resolved,String actor) {
        var f = plan.flow();
        boolean gate = result.pending()!=null;
        boolean approvalWait = gate && !dry;
        boolean callbackWait = result.pendingWait()!=null && !dry;
        boolean wait = approvalWait || callbackWait;
        boolean uncertain = "FAILED".equals(result.status()) &&
                jdbc.queryForObject("SELECT count(*) FROM effect_log WHERE execution_id=?",Integer.class,g.id())>0;
        String status = uncertain ? "RECONCILE" : (gate && dry) ? "SUCCESS"
                : callbackWait ? "WAITING_CALLBACK" : result.status();
        String approval = approvalWait ? "apr_"+Crypto.randomToken(18) : null;
        tx.executeWithoutResult(t -> {
            if (resolved!=null)
                jdbc.update("UPDATE approvals SET status='APPROVED',resolved_at=?,resolved_by=? WHERE id=? AND status='PROCESSING'",
                        now(),actor,resolved);
            if (approvalWait) {
                var p = result.pending();
                var review = new LinkedHashMap<String,Object>(p.dryRunDiff());
                review.put("traceId",g.trace());
                review.put("flowVersion",g.version());
                review.put("operationId",g.operation());
                review.put("possibleEffects",Dsl.nodes(f.dsl()).stream()
                        .filter(node -> FlowPolicy.effect(node.kind()))
                        .map(node -> {
                            var details = new LinkedHashMap<String,Object>();
                            details.put("node",node.id());
                            details.put("kind",node.kind());
                            details.put("label",node.label());
                            var cfg = node.config();
                            if (cfg != null) {
                                var conn = plan.connections().get(cfg.path("connectionId").asText(""));
                                if (conn != null) details.put("connection",conn.name());
                                if (cfg.hasNonNull("url")) {
                                    var uri = java.net.URI.create(cfg.get("url").asText());
                                    details.put("host",uri.getHost());
                                }
                                if (cfg.hasNonNull("method")) details.put("method",cfg.get("method").asText());
                                if (cfg.hasNonNull("sql")) details.put("expectedRows",cfg.path("expectedRows").asInt(1));
                            }
                            return details;
                        }).toList());
                jdbc.update("INSERT INTO approvals (id,type,execution_id,flow_id,flow_name,tool_name,client_source,requester,risk_tier,summary,target_system,dry_run_diff_json,status,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        approval,"WRITE_APPROVAL",g.id(),f.id(),f.name(),f.toolName(),channel,g.subject(),f.riskTier(),
                        p.summary(),p.targetSystem(),writeJson(review),"PENDING",now());
            }
            jdbc.update("UPDATE executions SET status=?,output_json=?,steps_json=?,pending_node_id=?,duration_ms=?,error=?,finished_at=? WHERE id=?",
                    status,writeJson(result.output()),writeJson(result.steps()),wait ? result.pendingNodeId() : null,
                    elapsed+result.durationMs(),result.error(),wait ? null : now(),g.id());
        });
        var view = executionView(g.id());
        view.put("approvalRequired",gate);
        if (approvalWait) view.put("approvalId",approval);
        if (dry && gate) view.put("dryRunSummary",result.pending());
        if (callbackWait && result.pendingWait()!=null) {
            view.put("waitingCallback", true);
            view.put("callbackToken", result.pendingWait().token());
            view.put("callbackPath", result.pendingWait().callbackPath());
            view.put("waitExpiresAt", result.pendingWait().expiresAt());
            view.put("waitKind", result.pendingWait().kind());
        }
        if (dry) view.put("plannedSteps",Dsl.nodes(f.dsl()).stream()
                .filter(n -> FlowPolicy.effect(n.kind()) && !"compensate".equals(n.kind()))
                .map(n -> Map.of("kind",n.kind(),"label",n.label())).toList());
        return view;
    }

    public Map<String,Object> ownedExecution(Caller caller,String id) {
        if (jdbc.queryForObject("SELECT count(*) FROM execution_guard WHERE execution_id=? AND subject=?",
                Integer.class,id,caller.subject())!=1) throw new Problem(404,"EXECUTION_NOT_FOUND");
        caller.require(guard(id).flowId(),"status");
        return executionView(id);
    }

    public Map<String, Object> executionView(String id) {
        var rows = jdbc.queryForList(EXECUTION_QUERY+" WHERE e.id=?",id);
        if (rows.isEmpty()) throw new Problem(404,"EXECUTION_NOT_FOUND");
        var m = view(rows.getFirst());
        m.put("effects",jdbc.queryForList("SELECT node_id,state FROM effect_log WHERE execution_id=?",id));
        var aps = jdbc.queryForList("SELECT * FROM approvals WHERE execution_id=? ORDER BY CASE WHEN status='PENDING' THEN 0 ELSE 1 END,created_at DESC",id);
        if (!aps.isEmpty()) {
            m.put("approval",approvalView(aps.getFirst()));
            m.put("approvalId",aps.getFirst().get("id"));
        }
        return m;
    }

    private static final String EXECUTION_QUERY = "SELECT e.*,g.subject,g.trace_id,g.revision FROM executions e LEFT JOIN execution_guard g ON g.execution_id=e.id";

    private Map<String,Object> view(Map<String,Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("executionId", r.get("id"));
        m.put("flowId", r.get("flow_id"));
        m.put("flowName", r.get("flow_name"));
        m.put("triggerSource", r.get("trigger_source"));
        m.put("status", r.get("status"));
        m.put("dryRun", ((Number) r.get("dry_run")).intValue() != 0);
        m.put("idempotencyKey", r.get("idempotency_key"));
        m.put("input", parseAny(str(r.get("input_json"))));
        m.put("output", parseAny(str(r.get("output_json"))));
        m.put("steps", parseSteps(str(r.get("steps_json"))));
        m.put("pendingNodeId", r.get("pending_node_id"));
        m.put("durationMs", r.get("duration_ms"));
        m.put("error", r.get("error"));
        m.put("createdAt", r.get("created_at"));
        m.put("finishedAt", r.get("finished_at"));
        m.put("traceId",r.get("trace_id"));
        m.put("subject",r.get("subject"));
        m.put("flowVersion",r.get("revision"));
        return m;
    }

    public List<Map<String,Object>> listExecutions() {
        return jdbc.queryForList("""
                SELECT e.id,e.flow_id,e.flow_name,e.trigger_source,e.status,e.dry_run,e.idempotency_key,
                       e.pending_node_id,e.duration_ms,e.error,e.created_at,e.finished_at,
                       g.subject,g.trace_id,g.revision
                FROM executions e LEFT JOIN execution_guard g ON g.execution_id=e.id
                ORDER BY e.created_at DESC,e.id DESC LIMIT 200
                """)
                .stream().map(this::view).toList();
    }

    public Map<String,Object> replay(String executionId) {
        var exec = executionView(executionId);
        if (!Boolean.TRUE.equals(exec.get("dryRun"))) throw new Problem(409,"REPLAY_REQUIRES_NEW_OPERATION");
        return run(str(exec.get("flowId")),parseMap(writeJson(exec.get("input"))),true,"Studio · Dry-Run",null,"admin");
    }

    /* ------------------------------------------------------------------ */
    /* Approvals                                                           */
    /* ------------------------------------------------------------------ */

    public Map<String, Object> approvalView(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("type", r.get("type"));
        m.put("executionId", r.get("execution_id"));
        m.put("flowId", r.get("flow_id"));
        m.put("flowName", r.get("flow_name"));
        m.put("toolName", r.get("tool_name"));
        m.put("clientSource", r.get("client_source"));
        m.put("requester", r.get("requester"));
        m.put("riskTier", r.get("risk_tier"));
        m.put("summary", r.get("summary"));
        m.put("targetSystem", r.get("target_system"));
        m.put("dryRunDiff", parseAny(str(r.get("dry_run_diff_json"))));
        m.put("status", r.get("status"));
        m.put("createdAt", r.get("created_at"));
        m.put("resolvedAt", r.get("resolved_at"));
        m.put("resolvedBy", r.get("resolved_by"));
        return m;
    }

    public List<Map<String, Object>> listApprovals(String status) {
        List<Map<String, Object>> rows = (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status))
                ? jdbc.queryForList("SELECT * FROM approvals ORDER BY created_at DESC")
                : jdbc.queryForList("SELECT * FROM approvals WHERE status = ? ORDER BY created_at DESC", status.toUpperCase());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(approvalView(r));
        return out;
    }

    public Map<String,Object> resolveApproval(String approvalId,String action,String actor) {
        if (!Set.of("approved","rejected").contains(action)) throw new Problem(400,"BAD_ACTION");
        var rows = jdbc.queryForList("SELECT * FROM approvals WHERE id=?",approvalId);
        if (rows.isEmpty()) throw new Problem(404,"APPROVAL_NOT_FOUND");
        var ap = rows.getFirst();
        if (!"PENDING".equals(ap.get("status"))) throw new Problem(409,"ALREADY_RESOLVED");
        String id = str(ap.get("execution_id"));
        if ("rejected".equals(action)) {
            tx.executeWithoutResult(t -> {
                if (jdbc.update("UPDATE approvals SET status='REJECTED',resolved_at=?,resolved_by=? WHERE id=? AND status='PENDING'",
                        now(),actor,approvalId)!=1) throw new Problem(409,"ALREADY_RESOLVED");
                jdbc.update("UPDATE executions SET status='REJECTED',finished_at=? WHERE id=? AND status='WAITING_APPROVAL'",now(),id);
            });
            return executionView(id);
        }
        var g = guard(id);
        var exec = jdbc.queryForMap("SELECT * FROM executions WHERE id=?",id);
        if (!"WAITING_APPROVAL".equals(exec.get("status"))) throw new Problem(409,"ALREADY_RESOLVED");
        var input = parseMap(str(exec.get("input_json")));
        var f = requireFlow(g.flowId());
        var plan = plan(f,false);
        if (!g.version().equals(plan.version())) throw new Problem(409,"PLAN_CHANGED");
        recheck(g,input);
        String node = str(exec.get("pending_node_id"));
        var prior = parseSteps(str(exec.get("steps_json")));
        if (prior.isEmpty()) throw new Problem(409,"MISSING_APPROVAL_CONTEXT");
        tx.executeWithoutResult(t -> {
            if (jdbc.update("UPDATE approvals SET status='PROCESSING' WHERE id=? AND status='PENDING'",approvalId)!=1
                    || jdbc.update("UPDATE executions SET status='RUNNING' WHERE id=? AND status='WAITING_APPROVAL' AND pending_node_id=?",id,node)!=1)
                throw new Problem(409,"ALREADY_RESOLVED");
        });
        var result = executor(plan,g,input).resume(f.dsl(),input,prior,node,
                Map.of("decision","approved","approvedBy",actor),false,f.riskTier());
        return finish(plan,g,result,str(ap.get("client_source")),false,
                ((Number)exec.get("duration_ms")).longValue(),approvalId,actor);
    }

    public Map<String,Object> resumeCallback(String token, Map<String,Object> payload) {
        if (token == null || token.isBlank()) throw new Problem(404, "CALLBACK_NOT_FOUND", "回调令牌无效");
        String hash = Crypto.sha256Hex(token);
        long epoch = Instant.now().getEpochSecond();
        var rows = jdbc.queryForList("SELECT * FROM async_waits WHERE token_hash=?", hash);
        if (rows.isEmpty()) throw new Problem(404, "CALLBACK_NOT_FOUND", "回调令牌无效");
        var waitRow = rows.getFirst();
        String waitStatus = str(waitRow.get("status"));
        if (!"PENDING".equals(waitStatus)) throw new Problem(409, "CALLBACK_USED", "回调令牌已使用或已失效");
        long expires = ((Number) waitRow.get("expires")).longValue();
        if (expires <= epoch) {
            jdbc.update("UPDATE async_waits SET status='EXPIRED', completed_at=? WHERE token_hash=? AND status='PENDING'", now(), hash);
            throw new Problem(410, "CALLBACK_EXPIRED", "回调令牌已过期");
        }
        String execId = str(waitRow.get("execution_id"));
        String nodeId = str(waitRow.get("node_id"));
        var execRows = jdbc.queryForList("SELECT * FROM executions WHERE id=?", execId);
        if (execRows.isEmpty()) throw new Problem(404, "EXECUTION_NOT_FOUND");
        var exec = execRows.getFirst();
        if (!"WAITING_CALLBACK".equals(str(exec.get("status"))))
            throw new Problem(409, "EXECUTION_NOT_WAITING", "执行当前不在等待回调状态");
        var g = guard(execId);
        var input = parseMap(str(exec.get("input_json")));
        var priorSteps = parseSteps(str(exec.get("steps_json")));
        var f = requireFlow(g.flowId());
        var plan = plan(f, false);
        if (!g.version().equals(plan.version())) throw new Problem(409, "PLAN_CHANGED");
        recheck(g, input);
        Map<String,Object> safePayload = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        tx.executeWithoutResult(t -> {
            int updatedWait = jdbc.update(
                    "UPDATE async_waits SET status='PROCESSING' WHERE token_hash=? AND status='PENDING' AND expires>?",
                    hash, epoch);
            if (updatedWait != 1) throw new Problem(409, "CALLBACK_USED", "回调令牌已使用");
            int updatedExec = jdbc.update("UPDATE executions SET status='RUNNING' WHERE id=? AND status='WAITING_CALLBACK'", execId);
            if (updatedExec != 1) throw new Problem(409, "EXECUTION_NOT_WAITING");
        });
        try {
            long elapsed = exec.get("duration_ms") instanceof Number n ? n.longValue() : 0L;
            var result = executor(plan, g, input).resumeWait(f.dsl(), input, priorSteps, nodeId, safePayload, false, f.riskTier());
            var view = finish(plan, g, result, str(exec.get("trigger_source")), false, elapsed, null, "callback");
            jdbc.update("UPDATE async_waits SET status='COMPLETED', completed_at=? WHERE token_hash=?", now(), hash);
            return callbackReceipt(view);
        } catch (RuntimeException e) {
            String msg = e instanceof Problem p ? p.getMessage() : str(e.getMessage());
            jdbc.update("UPDATE executions SET status='RECONCILE', error=?, finished_at=? WHERE id=? AND status='RUNNING'",
                    msg, now(), execId);
            jdbc.update("UPDATE async_waits SET status='FAILED', completed_at=? WHERE token_hash=?", now(), hash);
            throw e;
        }
    }

    private Map<String,Object> callbackReceipt(Map<String,Object> view) {
        Map<String,Object> out = new LinkedHashMap<>();
        Object status = view.get("status");
        out.put("ok", !Set.of("FAILED", "RECONCILE").contains(str(status)));
        out.put("executionId", view.get("executionId"));
        out.put("status", status);
        for (String k : List.of("approvalRequired", "approvalId", "waitingCallback", "callbackToken",
                "callbackPath", "waitExpiresAt", "waitKind", "error")) {
            if (view.get(k) != null) out.put(k, view.get(k));
        }
        return out;
    }

    public Map<String,Object> asyncWaits() {
        List<Map<String,Object>> items = jdbc.queryForList("""
                SELECT w.execution_id,w.flow_id,w.node_id,w.kind,w.status,w.expires,w.created_at,w.completed_at,
                       e.flow_name,e.status AS execution_status
                FROM async_waits w LEFT JOIN executions e ON e.id=w.execution_id
                ORDER BY w.created_at DESC LIMIT 200
                """);
        return Map.of("items", items);
    }

    /* ------------------------------------------------------------------ */
    /* Overview & Seed                                                     */
    /* ------------------------------------------------------------------ */

    public Map<String, Object> overview() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("flows", count("SELECT COUNT(*) FROM flows"));
        m.put("published", count("SELECT COUNT(*) FROM flows WHERE status = 'PUBLISHED'"));
        m.put("mcpTools", count("SELECT COUNT(*) FROM flows WHERE status='PUBLISHED' AND mcp_enabled = 1"));
        m.put("connections", count("SELECT COUNT(*) FROM connections"));
        m.put("pendingApprovals", count("SELECT COUNT(*) FROM approvals WHERE status = 'PENDING'"));
        m.put("executions", count("SELECT COUNT(*) FROM executions"));
        m.put("importJobs", count("SELECT COUNT(*) FROM import_jobs"));
        m.put("apiKeys", count("SELECT COUNT(*) FROM api_keys WHERE revoked = 0"));
        return m;
    }

    private int count(String sql) {
        Integer n = jdbc.queryForObject(sql, Integer.class);
        return n == null ? 0 : n;
    }

    public void seedFlows(JsonNode flowsArr) {
        if (flowsArr == null || !flowsArr.isArray() || countFlows() > 0) return;
        for (JsonNode f : flowsArr) {
            JsonNode dsl = f.get("dsl");
            if (dsl == null || !dsl.isObject()) continue;
            String id = dsl.path("id").asText(f.path("id").asText(""));
            if (id.isBlank()) continue;
            String created = f.hasNonNull("createdAt") ? f.get("createdAt").asText() : now();
            String updated = f.hasNonNull("updatedAt") ? f.get("updatedAt").asText() : created;
            String status = "DRAFT";
            insertFlowRow(id, dsl.path("name").asText(), dsl.path("description").asText(""), status, dsl, created, updated);
        }
    }

    public void seedExecutions(JsonNode arr) {
        if (arr == null || !arr.isArray() || count("SELECT COUNT(*) FROM executions") > 0) return;
        for (JsonNode e : arr) {
            jdbc.update(
                    "INSERT INTO executions (id, flow_id, flow_name, trigger_source, status, dry_run, idempotency_key, input_json, output_json, steps_json, pending_node_id, duration_ms, error, created_at, finished_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    e.path("id").asText(), e.path("flowId").asText(), e.path("flowName").asText(),
                    e.path("triggerSource").asText("Manual"), e.path("status").asText("SUCCESS"),
                    e.path("dryRun").asBoolean(false) ? 1 : 0,
                    e.hasNonNull("idempotencyKey") ? e.get("idempotencyKey").asText() : null,
                    writeJson(e.has("input") ? e.get("input") : Map.of()),
                    writeJson(e.has("output") ? e.get("output") : Map.of()),
                    writeJson(e.has("steps") ? e.get("steps") : List.of()),
                    e.hasNonNull("pendingNodeId") ? e.get("pendingNodeId").asText() : null,
                    e.path("durationMs").asLong(0), e.hasNonNull("error") ? e.get("error").asText() : null,
                    e.path("createdAt").asText(now()),
                    e.hasNonNull("finishedAt") ? e.get("finishedAt").asText() : null);
        }
    }

    public void seedApprovals(JsonNode arr) {
        if (arr == null || !arr.isArray() || count("SELECT COUNT(*) FROM approvals") > 0) return;
        for (JsonNode a : arr) {
            jdbc.update(
                    "INSERT INTO approvals (id, type, execution_id, flow_id, flow_name, tool_name, client_source, requester, risk_tier, summary, target_system, dry_run_diff_json, status, created_at, resolved_at, resolved_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    a.path("id").asText(), a.path("type").asText("WRITE_APPROVAL"),
                    a.path("executionId").asText(), a.path("flowId").asText(), a.path("flowName").asText(),
                    a.path("toolName").asText(), a.path("clientSource").asText("API"), a.path("requester").asText("api-client"),
                    a.path("riskTier").asText("guarded_write"), a.path("summary").asText(""),
                    a.path("targetSystem").asText(""), writeJson(a.has("dryRunDiff") ? a.get("dryRunDiff") : Map.of()),
                    a.path("status").asText("PENDING"), a.path("createdAt").asText(now()),
                    a.hasNonNull("resolvedAt") ? a.get("resolvedAt").asText() : null,
                    a.hasNonNull("resolvedBy") ? a.get("resolvedBy").asText() : null);
        }
    }

    /* ------------------------------------------------------------------ */
    /* JSON helpers                                                        */
    /* ------------------------------------------------------------------ */

    private String writeJson(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (Exception e) {
            throw new Problem(500, "JSON_ERROR", e.getMessage());
        }
    }

    private Object parseAny(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return json.readValue(s, Object.class);
        } catch (Exception e) {
            return s;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseMap(String s) {
        Object v = parseAny(s);
        return v instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
    }

    private List<Step> parseSteps(String s) {
        if (s == null || s.isBlank()) return new ArrayList<>();
        try {
            return json.readValue(s, new TypeReference<List<Step>>() {});
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
