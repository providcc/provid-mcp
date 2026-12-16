package cc.provid.mcp.action.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Server-side starters for new flows: blank / action-write / etl-doris. */
public final class FlowTemplates {
    private FlowTemplates() {}

    public static JsonNode build(
            ObjectMapper json,
            String template,
            String id,
            String name,
            String description,
            boolean mcpEnabled,
            String riskTier) {
        String tpl = template == null ? "blank" : template;
        return switch (tpl) {
            case "action-write" -> actionWrite(json, id, name, description, riskTier);
            case "etl-doris" -> etlDoris(json, id, name, description);
            default -> blank(json, id, name, description, mcpEnabled, riskTier);
        };
    }

    private static ObjectNode node(ObjectMapper json, String id, String category, String kind, String label,
                                   String description, int x, int y, ObjectNode config) {
        ObjectNode n = json.createObjectNode();
        n.put("id", id);
        n.put("category", category);
        n.put("kind", kind);
        n.put("label", label);
        if (description != null && !description.isBlank()) n.put("description", description);
        n.set("config", config == null ? json.createObjectNode() : config);
        ObjectNode pos = json.createObjectNode();
        pos.put("x", x);
        pos.put("y", y);
        n.set("position", pos);
        return n;
    }

    private static ObjectNode edge(ObjectMapper json, String id, String source, String target, String label) {
        ObjectNode e = json.createObjectNode();
        e.put("id", id);
        e.put("source", source);
        e.put("target", target);
        if (label != null && !label.isBlank()) e.put("label", label);
        return e;
    }

    private static ObjectNode mappingConfig(ObjectMapper json, String[][] pairs) {
        ObjectNode cfg = json.createObjectNode();
        ObjectNode mappings = json.createObjectNode();
        for (String[] p : pairs) mappings.put(p[0], p[1]);
        cfg.set("mappings", mappings);
        return cfg;
    }

    private static ObjectNode obj(ObjectMapper json, Object... kv) {
        ObjectNode o = json.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String key = String.valueOf(kv[i]);
            Object val = kv[i + 1];
            if (val instanceof String s) o.put(key, s);
            else if (val instanceof Integer n) o.put(key, n);
            else if (val instanceof Boolean b) o.put(key, b);
            else if (val instanceof JsonNode j) o.set(key, j);
        }
        return o;
    }

    private static void attachMcp(ObjectMapper json, ObjectNode dsl, String toolName, String description,
                                           String riskTier) {
        ObjectNode exposure = json.createObjectNode();
        ObjectNode mcp = json.createObjectNode();
        mcp.put("enabled", true);
        mcp.put("toolName", toolName);
        mcp.put("description", description);
        mcp.put("riskTier", riskTier);
        mcp.put("dryRunSupported", true);
        mcp.put("idempotencyKeyExpr", "input.requestId");
        mcp.put("auth", "bearer");
        exposure.set("mcp", mcp);
        dsl.set("exposure", exposure);
    }

    private static ObjectNode blank(ObjectMapper json, String id, String name, String description,
                                    boolean mcpEnabled, String riskTier) {
        ObjectNode dsl = json.createObjectNode();
        dsl.put("version", "1.0");
        dsl.put("id", id);
        dsl.put("name", name);
        dsl.put("description", description == null || description.isBlank()
                ? "空白集成流：拖入连接器、映射与护栏节点。"
                : description);
        ArrayNode tags = json.createArrayNode();
        dsl.set("tags", tags);
        ArrayNode nodes = json.createArrayNode();
        String toolName = toolNameFor(id, name);
        ObjectNode triggerCfg = json.createObjectNode();
        triggerCfg.put("auth", "bearer");
        nodes.add(node(json, "trigger", "trigger", "mcp_action",
                "MCP 入口",
                "外部触发本集成流。", 220, 0, triggerCfg));
        dsl.set("nodes", nodes);
        ArrayNode edges = json.createArrayNode();
        dsl.set("edges", edges);

        ObjectNode exposure = json.createObjectNode();
        if (mcpEnabled) {
            ObjectNode mcp = json.createObjectNode();
            mcp.put("enabled", true);
            mcp.put("toolName", toolName);
            mcp.put("description", description == null || description.isBlank() ? name : description);
            mcp.put("riskTier", riskTier == null ? "guarded_write" : riskTier);
            mcp.put("dryRunSupported", true);
            mcp.put("idempotencyKeyExpr", "input.requestId");
            mcp.put("auth", "bearer");
            exposure.set("mcp", mcp);
        }
        dsl.set("exposure", exposure);
        return dsl;
    }

    private static ObjectNode actionWrite(ObjectMapper json, String id, String name, String description, String riskTier) {
        ObjectNode dsl = json.createObjectNode();
        dsl.put("version", "1.0");
        dsl.put("id", id);
        dsl.put("name", name);
        dsl.put("description", description == null || description.isBlank()
                ? "面向 MCP 客户端的可审批、可预演写动作集成流。"
                : description);
        ArrayNode tags = json.createArrayNode();
        tags.add("业务动作");
        tags.add("写回");
        tags.add("审批");
        dsl.set("tags", tags);

        String toolName = toolNameFor(id, name);
        ObjectNode props = json.createObjectNode();
        props.set("requestId", obj(json, "type", "string", "description", "调用方生成的幂等请求号"));
        props.set("targetId", obj(json, "type", "string", "description", "目标业务记录 ID"));
        props.set("payload", obj(json, "type", "string", "description", "写入摘要或说明"));
        ObjectNode schema = json.createObjectNode();
        schema.put("type", "object");
        schema.set("properties", props);
        ArrayNode req = json.createArrayNode();
        req.add("requestId");
        req.add("targetId");
        schema.set("required", req);

        ArrayNode nodes = json.createArrayNode();
        nodes.add(node(json, "entry", "trigger", "mcp_action", "MCP 入口",
                "接收来自 MCP 客户端的结构化表单参数。", 220, 0,
                obj(json, "toolName", toolName, "inputSchema", schema, "idempotencyKeyExpr", "input.requestId")));
        nodes.add(node(json, "map", "transform", "mapping", "协议与字段映射",
                "把表单字段映射为目标系统协议结构。", 220, 115,
                mappingConfig(json, new String[][]{
                        {"targetId", "{{input.targetId}}"},
                        {"payload", "{{input.payload}}"}
                })));
        nodes.add(node(json, "approve", "control", "approval", "写操作审批卡点",
                "写操作挂起等待人工确认后继续。", 220, 230,
                obj(json, "timeoutSec", 43200, "message", "AI 助手请求执行写操作，请人工确认。")));
        nodes.add(node(json, "write", "connector", "http", "写回业务系统",
                "调用目标系统写入接口。", 220, 345,
                obj(json, "method", "POST", "path", "/v1/records", "bodyJson", obj(json,
                        "targetId", "{{input.targetId}}", "payload", "{{input.payload}}"))));
        dsl.set("nodes", nodes);

        ArrayNode edges = json.createArrayNode();
        edges.add(edge(json, "e1", "entry", "map", null));
        edges.add(edge(json, "e2", "map", "approve", null));
        edges.add(edge(json, "e3", "approve", "write", "已批准"));
        dsl.set("edges", edges);

        attachMcp(json, dsl, toolName,
                description == null || description.isBlank() ? name + "（支持 Dry-Run 与幂等）" : description,
                riskTier == null ? "guarded_write" : riskTier);
        return dsl;
    }

    private static ObjectNode etlDoris(ObjectMapper json, String id, String name, String description) {
        ObjectNode dsl = json.createObjectNode();
        dsl.put("version", "1.0");
        dsl.put("id", id);
        dsl.put("name", name);
        dsl.put("description", description == null || description.isBlank()
                ? "清洗业务数据后写入数仓，供数据查询服务读取。"
                : description);
        ArrayNode tags = json.createArrayNode();
        tags.add("ETL");
        tags.add("数仓");
        tags.add("数据查询供数");
        dsl.set("tags", tags);

        ArrayNode nodes = json.createArrayNode();
        nodes.add(node(json, "cron", "trigger", "schedule", "定时增量调度", "按 Cron 周期拉取增量数据。",
                220, 0, obj(json, "cron", "*/30 * * * *", "timezone", "Asia/Shanghai")));
        nodes.add(node(json, "read", "connector", "data_query", "受控读取业务数据", "以业务主体密钥经统一数据域查询已登记数据源。",
                220, 115, obj(json, "serviceId", "pg", "db", "demo",
                        "sql", "SELECT order_id, region, amount FROM demo.orders")));
        nodes.add(node(json, "map", "transform", "mapping", "清洗与口径标准化", "字段标准化与脱敏。",
                220, 230, mappingConfig(json, new String[][]{
                        {"workOrderNo", "{{steps.read.output.rows.0.order_id}}"},
                        {"qty", "{{steps.read.output.rows.0.amount}}"}
                })));
        nodes.add(node(json, "write", "connector", "jdbc_write", "写入分析数仓", "按列映射参数化批量写入数仓表。",
                220, 345, obj(json, "connectionId", "conn_doris", "table", "dwd_sync_table",
                        "columns", obj(json, "work_order_no", "{{steps.map.output.data.workOrderNo}}",
                                "qty", "{{steps.map.output.data.qty}}"),
                        "expectedRows", 1)));
        dsl.set("nodes", nodes);

        ArrayNode edges = json.createArrayNode();
        edges.add(edge(json, "e1", "cron", "read", null));
        edges.add(edge(json, "e2", "read", "map", null));
        edges.add(edge(json, "e3", "map", "write", null));
        dsl.set("edges", edges);
        dsl.set("exposure", json.createObjectNode());
        return dsl;
    }

    public static String toolNameFor(String id, String name) {
        String slug = id.replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", "").toLowerCase();
        if (!slug.isBlank()) return "act_" + slug;
        String fallback = name.replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", "").toLowerCase();
        return "act_" + (fallback.isBlank() ? "flow" : fallback);
    }
}
