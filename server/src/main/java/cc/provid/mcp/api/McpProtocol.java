package cc.provid.mcp.api;

import cc.provid.mcp.action.application.FlowService;
import cc.provid.mcp.action.application.McpActionService;
import cc.provid.mcp.data.application.DataActors;
import cc.provid.mcp.data.application.Queries;
import cc.provid.mcp.platform.AuditService;
import cc.provid.mcp.platform.Caller;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.LinkedHashMap;
import java.util.Map;

/** Unified stateless Streamable HTTP MCP endpoint with 12 tools and in-process source checks. */
@Configuration
public class McpProtocol {

    private static boolean connected(HttpServletResponse response) {
        try {
            if (!response.isCommitted()) response.setContentType("application/json;charset=UTF-8");
            var writer = response.getWriter();
            writer.write(' ');
            return !writer.checkError();
        } catch (Exception e) {
            return false;
        }
    }

    @Bean
    ServletRegistrationBean<HttpServletStatelessServerTransport> mcpServlet(
            Queries queries, DataActors dataActors, McpActionService actions, FlowService flows,
            AuditService audit, ObjectMapper json) {
        HttpServletStatelessServerTransport transport =
                HttpServletStatelessServerTransport.builder()
                        .messageEndpoint("/mcp")
                        .maxRequestSize(131072)
                        .contextExtractor(req -> McpTransportContext.create(Map.of(
                                "caller", req.getAttribute("caller"),
                                "response", req.getAttribute("response"))))
                        .build();

        var server = McpServer.sync(transport)
                .serverInfo("provid-mcp", "0.1.0")
                .capabilities(ServerCapabilities.builder().tools(false).build());

        for (McpTools.Spec spec : McpTools.ALL) {
            server.toolCall(spec.tool(), (ctx, req) -> {
                String tool = spec.tool().name();
                long start = System.currentTimeMillis();
                String actor = null;
                try {
                    Map<String, Object> args = req.arguments() == null ? Map.of() : req.arguments();
                    McpTools.validate(spec, args);
                    Caller caller = (Caller) ctx.get("caller");
                    if (caller == null) throw new Problem(401, "UNAUTHORIZED", "缺少调用身份");
                    actor = caller.subject();
                    requireScope(caller, "mcp:read");
                    Map<String, Object> data;
                    boolean isError;
                    switch (spec.domain()) {
                        case "data" -> {
                            if (tool.equals("run_select") && !caller.hasScope("mcp:sql"))
                                throw new Problem(403, "INSUFFICIENT_SCOPE", "需要 mcp:sql 权限");
                            var identity = dataActors.caller(caller.subject(), caller.hasScope("mcp:sql"));
                            HttpServletResponse response = (HttpServletResponse) ctx.get("response");
                            data = queries.call(identity, tool, args, () -> connected(response));
                            isError = data.containsKey("error");
                        }
                        case "action" -> {
                            if (tool.equals("execute_action") && !Boolean.TRUE.equals(args.get("dryRun")))
                                requireScope(caller, "mcp:write");
                            data = handleAction(tool, caller, args, actions, flows);
                            isError = Boolean.FALSE.equals(data.get("ok"));
                            recordActionAudit(audit, caller, tool, data, start);
                        }
                        default -> throw new Problem(400, "UNKNOWN_TOOL", "未知工具: " + tool);
                    }
                    return CallToolResult.builder()
                            .isError(isError)
                            .addTextContent(json.writeValueAsString(data))
                            .structuredContent(data)
                            .build();
                } catch (Problem p) {
                    if (spec.domain().equals("action"))
                        recordErrorAudit(audit, actor, spec.tool().name(), p.code(), start);
                    return errorResult(p.code(), p.getMessage());
                } catch (Exception e) {
                    if (spec.domain().equals("action"))
                        recordErrorAudit(audit, actor, spec.tool().name(), "SERVICE_UNAVAILABLE", start);
                    return errorResult("SERVICE_UNAVAILABLE", "服务暂不可用");
                }
            });
        }
        server.build();
        return new ServletRegistrationBean<>(transport, "/mcp");
    }

    private static void requireScope(Caller caller, String scope) {
        if (!caller.hasScope(scope))
            throw new Problem(403, "INSUFFICIENT_SCOPE", "需要 " + scope + " 权限");
    }

    private static Map<String, Object> handleAction(String tool, Caller caller, Map<String, Object> args,
                                                    McpActionService actions, FlowService flows) {
        return switch (tool) {
            case "list_actions" -> actions.listActions(caller, strOrNull(args.get("query")));
            case "get_action_schema" -> actions.getActionSchema(caller, requireArg(args, "action"));
            case "validate_or_dry_run", "execute_action" -> {
                var flow = flows.requireMcpFlowByToolName(requireArg(args, "action"));
                boolean dry = tool.equals("validate_or_dry_run") || Boolean.TRUE.equals(args.get("dryRun"));
                yield actions.invoke(caller, flow, asMap(args.get("input")), dry,
                        strOrNull(args.get("idempotencyKey")), "MCP");
            }
            case "get_execution_status" -> actions.getExecutionStatus(caller, requireArg(args, "executionId"));
            default -> throw new Problem(400, "UNKNOWN_TOOL", "未知工具: " + tool);
        };
    }

    private static void recordActionAudit(AuditService audit, Caller caller, String tool,
                                          Map<String, Object> data, long start) {
        if (caller == null) return;
        try {
            String status = data.get("status") == null ? "" : String.valueOf(data.get("status"));
            String error = data.get("error") == null ? "" : String.valueOf(data.get("error"));
            boolean errorResult = Boolean.FALSE.equals(data.get("ok"));
            Map<String, Object> detail = new LinkedHashMap<>();
            if (!status.isBlank()) detail.put("status", status);
            if (data.get("executionId") != null) detail.put("executionId", data.get("executionId"));
            if (data.get("approvalId") != null) detail.put("approvalId", data.get("approvalId"));
            String target = firstNonBlank(data.get("executionId"), data.get("action"));
            audit.record(caller.subject(), "SUBJECT", caller.subject(), "ACTION_EXEC", tool, target,
                    errorResult ? (error.isBlank() ? "ERROR" : error) : (status.isBlank() ? "OK" : status),
                    detail, "MCP", System.currentTimeMillis() - start);
        } catch (RuntimeException ignored) {
        }
    }

    private static void recordErrorAudit(AuditService audit, String actor, String tool, String code, long start) {
        if (actor == null) return;
        try {
            audit.record(actor, "SUBJECT", actor, "ACTION_EXEC", tool, null, code, null, "MCP",
                    System.currentTimeMillis() - start);
        } catch (RuntimeException ignored) {
        }
    }

    private static String firstNonBlank(Object... values) {
        for (Object v : values) {
            if (v != null && !String.valueOf(v).isBlank()) return String.valueOf(v);
        }
        return null;
    }

    private static CallToolResult errorResult(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("ok", false);
        err.put("error", code);
        err.put("message", message);
        try {
            return CallToolResult.builder()
                    .isError(true)
                    .addTextContent(new ObjectMapper().writeValueAsString(err))
                    .structuredContent(err)
                    .build();
        } catch (Exception e) {
            return CallToolResult.builder().isError(true).addTextContent("SERVICE_UNAVAILABLE").build();
        }
    }

    private static String requireArg(Map<String, Object> args, String key) {
        Object v = args.get(key);
        if (v == null || String.valueOf(v).isBlank())
            throw new Problem(400, "MISSING_ARGUMENT", "缺少必填参数: " + key);
        return String.valueOf(v);
    }

    private static String strOrNull(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o);
    }

    private static Map<String, Object> asMap(Object o) {
        if (o == null) return new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        }
        throw new Problem(400, "BAD_INPUT", "input 必须是 JSON 对象");
    }
}
