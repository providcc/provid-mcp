package cc.provid.mcp.api;

import cc.provid.mcp.platform.Problem;
import io.modelcontextprotocol.spec.McpSchema.JsonSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unified MCP tool contract exposed at /mcp: 7 data tools and 5 action tools. */
public final class McpTools {
    private McpTools() {}

    public record Spec(Tool tool, String domain, List<String> scopes) {}

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", description);
        return m;
    }

    private static Map<String, Object> dataProp(String key) {
        return switch (key) {
            case "period" -> Map.of("type", "object");
            case "metric_ids", "dimensions" -> Map.of("type", "array", "items", Map.of("type", "string"));
            case "filters", "comparisons" -> Map.of("type", "array", "items", Map.of("type", "object"));
            case "limit", "page", "page_size" -> Map.of("type", "integer", "minimum", 1, "maximum", 1000);
            case "require_complete_result" -> Map.of("type", "boolean");
            default -> Map.of("type", "string", "minLength", 1);
        };
    }

    private static Spec data(String name, String description, String required, String optional) {
        var fields = new LinkedHashMap<String, Object>();
        for (String key : (required + " " + optional + " serviceId").trim().split(" +")) {
            fields.put(key, dataProp(key));
        }
        List<String> scopes = name.equals("run_select") ? List.of("mcp:read", "mcp:sql") : List.of("mcp:read");
        Tool tool = Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(new JsonSchema("object", fields,
                        required.isEmpty() ? List.of() : List.of(required.split(" ")), false, null, null))
                .meta(Map.of("securitySchemes", List.of(Map.of("type", "oauth2", "scopes", scopes))))
                .annotations(new ToolAnnotations(null, true, false, null, null, null))
                .build();
        return new Spec(tool, "data", scopes);
    }

    private static Map<String, Object> objectInputProp() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("description", "动作输入字段（按照 get_action_schema 返回的 inputSchema 填写，关联查询结果时需提供 sourceRequestId 并先预演）");
        m.put("additionalProperties", true);
        return m;
    }

    private static Spec tool(String name, String domain, String description, Map<String, Object> fields,
                             List<String> required, List<String> scopes) {
        boolean write = name.equals("execute_action");
        var meta = new LinkedHashMap<String, Object>();
        meta.put("securitySchemes", List.of(Map.of("type", "oauth2", "scopes", scopes)));
        Tool tool = Tool.builder()
                .meta(meta)
                .annotations(new ToolAnnotations(null, !write, write, write ? Boolean.TRUE : null,
                        name.equals("execute_action"), null))
                .name(name)
                .description(description)
                .inputSchema(new JsonSchema("object", fields, required, false, null, null))
                .build();
        return new Spec(tool, domain, scopes);
    }

    public static final List<Spec> ALL = List.of(
            data("search_datasets", "搜索可见数据集和指标", "query", "limit page"),
            data("describe_dataset", "查看口径、授权字段与发布状态", "dataset_id", ""),
            data("query_metrics", "按已发布定义查询指标", "dataset_id metric_ids",
                    "dimensions filters period comparisons cursor expected_catalog_version limit require_complete_result"),
            data("list_databases", "列出可访问的逻辑命名空间", "", ""),
            data("list_tables", "列出已发布的表", "db", "prefix page page_size"),
            data("describe_table", "查看已授权字段", "db table", ""),
            data("run_select", "受控单表明细查询", "sql", "db page_size cursor require_complete_result"),

            tool("list_actions", "action", "列出当前可用的动作、风险等级和预演能力",
                    Map.of("query", prop("string", "可选：按工具名、标题或描述过滤")), List.of(), List.of("mcp:read")),
            tool("get_action_schema", "action", "获取指定动作的输入 JSON Schema、字段中文说明、风险等级与调用指引",
                    Map.of("action", prop("string", "动作名称")), List.of("action"), List.of("mcp:read")),
            tool("validate_or_dry_run", "action", "校验输入并预演，返回拟写入摘要和审批要求。预演不会写入外部系统。请在 execute_action 之前调用。",
                    Map.of("action", prop("string", "动作名称"), "input", objectInputProp(),
                            "client", prop("string", "来源客户端标识"), "requester", prop("string", "兼容字段，实际身份以授权为准")),
                    List.of("action", "input"), List.of("mcp:read")),
            tool("execute_action", "action", "正式执行写操作或集成流（可能触发人工审批返回 WAITING_APPROVAL）。必须提供稳定幂等键或由流程按业务字段生成",
                    Map.of("action", prop("string", "动作名称"), "input", objectInputProp(),
                            "dryRun", prop("boolean", "true 时等价于 validate_or_dry_run"),
                            "idempotencyKey", prop("string", "幂等键，相同键重复调用直接返回上次结果"),
                            "client", prop("string", "来源客户端标识"), "requester", prop("string", "兼容字段，实际身份以授权为准")),
                    List.of("action", "input"), List.of("mcp:read", "mcp:write")),
            tool("get_execution_status", "action", "查询本主体已授权动作的执行及审批回执",
                    Map.of("executionId", prop("string", "execute_action 返回的 executionId")),
                    List.of("executionId"), List.of("mcp:read"))
    );

    public static void validate(Spec spec, Map<String, Object> args) {
        var schema = spec.tool().inputSchema();
        Problem.require(
                args.keySet().containsAll(schema.required())
                        && schema.properties().keySet().containsAll(args.keySet()),
                "BAD_ARGUMENT");
        args.forEach((k, v) -> {
            Map<?, ?> property = (Map<?, ?>) schema.properties().get(k);
            Object type = property.get("type");
            boolean valid = switch (String.valueOf(type)) {
                case "object" -> v instanceof Map;
                case "integer" -> v instanceof Integer n && n >= 1 && n <= 1000;
                case "boolean" -> v instanceof Boolean;
                case "array" -> v instanceof List<?> l && l.size() <= 8;
                default -> v instanceof String s && !s.isBlank() && s.length() <= 4096;
            };
            if (!valid) throw new Problem(400, "BAD_ARGUMENT", "参数格式不正确: " + k);
        });
    }
}
