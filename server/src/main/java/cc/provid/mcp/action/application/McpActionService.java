package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.platform.Caller;
import cc.provid.mcp.action.application.FlowService.FlowRecord;
import cc.provid.mcp.action.core.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class McpActionService {
    private final FlowService flows;
    private final ObjectMapper json;

    public McpActionService(FlowService flows, ObjectMapper json) {
        this.flows = flows;
        this.json = json;
    }

    public Map<String,Object> listActions(Caller caller, String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        var actions = flows.mcpEnabledFlows().stream()
                .filter(f -> caller.can(f.id(),"discover"))
                .filter(f -> (f.toolName()+" "+f.name()+" "+Dsl.description(f.dsl())).toLowerCase(Locale.ROOT).contains(q))
                .map(f -> description(f,false)).toList();
        return Map.of("ok",true,"count",actions.size(),"actions",actions);
    }

    public Map<String,Object> getActionSchema(Caller caller, String name) {
        var f = flows.requireMcpFlowByToolName(name);
        caller.require(f.id(),"discover");
        return description(f,true);
    }

    private Map<String,Object> description(FlowRecord f, boolean full) {
        var schema = Dsl.inputSchema(json,f.dsl());
        var out = new LinkedHashMap<String,Object>();
        out.put("ok",true);
        out.put("action",f.toolName());
        out.put("title",f.name());
        out.put("description",Dsl.description(f.dsl()));
        out.put("riskTier",f.riskTier());
        out.put("dryRunSupported",f.dryRunSupported());
        out.put("idempotencyKeyExpr",f.idempotencyKeyExpr());
        out.put("requiredFields",schema.path("required"));
        out.put("sourceRequired",f.dsl().has("dataSource"));
        if (full) {
            out.put("inputSchema",schema);
            out.put("hint","先预演，再以相同输入和稳定业务幂等键提交。关联数据时在 input 传 sourceRequestId。");
        }
        return out;
    }

    public Map<String,Object> invoke(Caller caller, FlowRecord f, Map<String,Object> input,
                                     boolean dry, String idem, String channel) {
        caller.require(f.id(),dry ? "preview" : "execute");
        if (dry && !f.dryRunSupported()) throw new Problem(400,"DRY_RUN_DISABLED");
        var errors = InputValidator.validate(Dsl.inputSchema(json,f.dsl()),input);
        if (!errors.isEmpty()) return Map.of("ok",false,"stage","validation","action",f.toolName(),"errors",errors);
        var result = flows.runAuthorized(f,input,dry,channel,idem,caller);
        var out = receipt(result);
        out.put("stage",dry ? "dry_run" : "execute");
        if (dry) out.put("summary",Map.of("possibleTargets",result.get("plannedSteps"),
                "approvalRequired",result.get("approvalRequired"),"inputFields",input.keySet()));
        out.put("action",f.toolName());
        out.put("riskTier",f.riskTier());
        return out;
    }

    // Internal inputs, connector results, approval diffs and diagnostic messages stay in the console.
    private Map<String,Object> receipt(Map<String,Object> view) {
        var out = new LinkedHashMap<String,Object>();
        for (String k : List.of("executionId","status","approvalId","approvalRequired","dryRun",
                "durationMs","traceId","flowVersion","idempotentReplay","createdAt","finishedAt")) {
            if (view.get(k) != null) out.put(k,view.get(k));
        }
        String status = String.valueOf(view.get("status"));
        boolean ok = Set.of("SUCCESS","WAITING_APPROVAL").contains(status);
        out.put("ok",ok);
        if (!ok) out.put("error",status);
        if ("RECONCILE".equals(status)) out.put("hint","请核对下游业务回执，不要换键重试。");
        if ("WAITING_APPROVAL".equals(status)) out.put("hint","等待人工审批，请按 executionId 查询状态。");
        if ("SUCCESS".equals(status) && Boolean.TRUE.equals(view.get("dryRun")))
            out.put("hint","仅完成预演，未执行写入。");
        return out;
    }

    public Map<String,Object> getExecutionStatus(Caller caller,String executionId) {
        return receipt(flows.ownedExecution(caller,executionId));
    }
}
