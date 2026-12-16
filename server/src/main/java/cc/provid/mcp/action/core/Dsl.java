package cc.provid.mcp.action.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Helpers for reading and validating the declarative Flow DSL v1.0. */
public final class Dsl {
    private Dsl() {}

    public record NodeDef(String id, String category, String kind, String label, String description, JsonNode config) {}
    public record EdgeDef(String id, String source, String target, String label) {}

    public static List<NodeDef> nodes(JsonNode dsl) {
        List<NodeDef> out = new ArrayList<>();
        if (dsl == null) return out;
        JsonNode arr = dsl.path("nodes");
        if (!arr.isArray()) return out;
        for (JsonNode n : arr) {
            String desc = n.hasNonNull("description") ? n.get("description").asText() : "";
            JsonNode cfg = n.has("config") && n.get("config").isObject() ? n.get("config") : null;
            out.add(new NodeDef(
                    n.path("id").asText(),
                    n.path("category").asText(""),
                    n.path("kind").asText(""),
                    n.path("label").asText(""),
                    desc,
                    cfg));
        }
        return out;
    }

    public static List<EdgeDef> edges(JsonNode dsl) {
        List<EdgeDef> out = new ArrayList<>();
        if (dsl == null) return out;
        JsonNode arr = dsl.path("edges");
        if (!arr.isArray()) return out;
        for (JsonNode e : arr) {
            String label = e.hasNonNull("label") ? e.get("label").asText() : null;
            out.add(new EdgeDef(
                    e.path("id").asText(),
                    e.path("source").asText(),
                    e.path("target").asText(),
                    label == null || label.isBlank() ? null : label));
        }
        return out;
    }

    public static JsonNode mcpExposure(JsonNode dsl) {
        return dsl == null ? null : dsl.path("exposure").path("mcp");
    }

    public static boolean mcpEnabled(JsonNode dsl) {
        return mcpExposure(dsl) != null && mcpExposure(dsl).path("enabled").asBoolean(false);
    }

    public static String toolName(JsonNode dsl, String fallback) {
        JsonNode mcp = mcpExposure(dsl);
        if (mcp != null && mcp.hasNonNull("toolName") && !mcp.get("toolName").asText().isBlank()) {
            return mcp.get("toolName").asText();
        }
        for (NodeDef n : nodes(dsl)) {
            if ("mcp_action".equals(n.kind())) {
                String t = n.config() == null ? "" : n.config().path("toolName").asText("");
                if (!t.isBlank()) return t;
            }
        }
        return fallback;
    }

    public static String riskTier(JsonNode dsl, String fallback) {
        JsonNode mcp = mcpExposure(dsl);
        if (mcp != null && mcp.hasNonNull("riskTier")) {
            String v = mcp.get("riskTier").asText();
            if (!v.isBlank()) return v;
        }
        return fallback == null ? "guarded_write" : fallback;
    }

    public static boolean dryRunSupported(JsonNode dsl) {
        JsonNode mcp = mcpExposure(dsl);
        return mcp == null || !mcp.has("dryRunSupported") || mcp.get("dryRunSupported").asBoolean(true);
    }

    public static String idempotencyKeyExpr(JsonNode dsl) {
        JsonNode mcp = mcpExposure(dsl);
        if (mcp != null && mcp.hasNonNull("idempotencyKeyExpr")) {
            return mcp.get("idempotencyKeyExpr").asText("");
        }
        for (NodeDef n : nodes(dsl)) {
            if ("mcp_action".equals(n.kind()) && n.config() != null && n.config().hasNonNull("idempotencyKeyExpr")) {
                return n.config().get("idempotencyKeyExpr").asText("");
            }
        }
        return "";
    }

    public static String description(JsonNode dsl) {
        if (dsl == null) return "";
        JsonNode mcp = mcpExposure(dsl);
        if (mcp != null && mcp.hasNonNull("description") && !mcp.get("description").asText().isBlank()) {
            return mcp.get("description").asText();
        }
        return dsl.path("description").asText("");
    }

    public static ObjectNode inputSchema(ObjectMapper json, JsonNode dsl) {
        for (NodeDef n : nodes(dsl)) {
            if (Set.of("mcp_action","webhook").contains(n.kind()) && n.config() != null) {
                JsonNode schema = n.config().path("inputSchema");
                if (schema.isObject()) return withSource(dsl,schema);
            }
            if ("schema_validate".equals(n.kind()) && n.config() != null) {
                JsonNode schema = n.config().path("schema");
                if (schema.isObject()) return withSource(dsl,schema);
            }
        }
        ObjectNode empty = json.createObjectNode();
        empty.put("type", "object");
        empty.set("properties", json.createObjectNode());
        empty.set("required", json.createArrayNode());
        return empty;
    }

    private static ObjectNode withSource(JsonNode dsl,JsonNode schema) {
        ObjectNode copy = schema.deepCopy();
        if (dsl.has("dataSource")) {
            copy.withObjectProperty("properties").putObject("sourceRequestId")
                    .put("type","string").put("description","查询工具返回的单行明细来源凭证");
            var required = copy.withArray("required");
            if (java.util.stream.StreamSupport.stream(required.spliterator(),false)
                    .noneMatch(v -> "sourceRequestId".equals(v.asText()))) required.add("sourceRequestId");
        }
        return copy;
    }

    /** Structural validation; returns an error message or null when valid. */
    public static String validate(JsonNode dsl) {
        if (dsl == null || !dsl.isObject()) return "Flow DSL 必须是 JSON 对象";
        if (!"1.0".equals(dsl.path("version").asText())) return "仅支持 Flow DSL version=1.0";
        if (dsl.path("name").asText("").isBlank()) return "Flow 名称不能为空";
        JsonNode nodes = dsl.path("nodes");
        if (!nodes.isArray() || nodes.isEmpty()) return "Flow 至少包含一个节点";
        Set<String> ids = new HashSet<>();
        for (JsonNode n : nodes) {
            String id = n.path("id").asText("");
            if (id.isBlank()) return "节点缺少 id";
            if (!ids.add(id)) return "节点 id 重复: " + id;
            if (n.path("kind").asText("").isBlank()) return "节点 " + id + " 缺少 kind";
            if (n.path("category").asText("").isBlank()) return "节点 " + id + " 缺少 category";
            if (n.path("label").asText("").isBlank()) return "节点 " + id + " 缺少 label";
        }
        JsonNode edges = dsl.path("edges");
        if (edges.isArray()) {
            for (JsonNode e : edges) {
                String s = e.path("source").asText("");
                String t = e.path("target").asText("");
                if (!ids.contains(s)) return "连线引用了不存在的源节点: " + s;
                if (!ids.contains(t)) return "连线引用了不存在的目标节点: " + t;
            }
        }
        return null;
    }
}
