package cc.provid.mcp.api;

import cc.provid.mcp.action.application.ConnectionService;
import cc.provid.mcp.action.application.FlowService;
import cc.provid.mcp.action.application.ImportService;
import cc.provid.mcp.action.application.NodeCatalogService;
import cc.provid.mcp.platform.AuditService;
import cc.provid.mcp.platform.RequestActor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/action")
public class ActionAdminController {
    private final FlowService flows;
    private final ConnectionService connections;
    private final ImportService imports;
    private final NodeCatalogService nodeCatalog;
    private final AuditService audit;
    private final String publicUrl;
    private final String client;
    private final String redirect;

    public ActionAdminController(FlowService flows, ConnectionService connections, ImportService imports,
                                 NodeCatalogService nodeCatalog, AuditService audit,
                                 @Value("${provid-mcp.public-url:http://localhost:8080}") String publicUrl,
                                 @Value("${provid-mcp.client:provid-mcp-local}") String client,
                                 @Value("${provid-mcp.redirect:}") String redirect) {
        this.flows = flows;
        this.connections = connections;
        this.imports = imports;
        this.nodeCatalog = nodeCatalog;
        this.audit = audit;
        this.publicUrl = publicUrl.replaceFirst("/$", "");
        this.client = client;
        this.redirect = redirect;
    }

    private void log(String action, String target, Map<String, Object> detail) {
        try {
            String actor = RequestActor.current().name();
            audit.record(actor, "USER", actor, "ACTION_GOVERNANCE", action, target, "OK", detail, "console", 0);
        } catch (RuntimeException ignored) {
        }
    }

    @GetMapping("/node-catalog")
    public Map<String, Object> nodeCatalog() {
        RequestActor.current();
        return nodeCatalog.catalog();
    }

    @PostMapping("/callbacks/{token}")
    public Map<String, Object> callback(@PathVariable String token,
                                        @RequestBody(required = false) Map<String, Object> payload) {
        return flows.resumeCallback(token, payload == null ? Map.of() : payload);
    }

    @GetMapping("/async-waits")
    public Map<String, Object> asyncWaits() {
        RequestActor.current();
        return flows.asyncWaits();
    }

    /* ---------------- Flows ---------------- */

    @GetMapping("/flows")
    public List<Map<String, Object>> listFlows() {
        RequestActor.current();
        return flows.listFlows();
    }

    @PostMapping("/flows")
    public Map<String, Object> createFlow(@RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        var created = flows.createFlow(body == null ? Map.of() : body);
        log("flow.create", String.valueOf(created.get("id")), Map.of("name", String.valueOf(created.get("name"))));
        return created;
    }

    @GetMapping("/flows/{id}")
    public Map<String, Object> getFlow(@PathVariable String id) {
        RequestActor.current();
        return flows.getFlow(id);
    }

    @PutMapping("/flows/{id}")
    public Map<String, Object> updateFlow(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        var updated = flows.updateFlow(id, body == null ? Map.of() : body);
        log("flow.update", id, Map.of("status", String.valueOf(updated.get("status"))));
        return updated;
    }

    @PatchMapping("/flows/{id}/mcp")
    public Map<String, Object> patchMcp(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        return flows.patchMcp(id, body == null ? Map.of() : body);
    }

    @DeleteMapping("/flows/{id}")
    public Map<String, Object> deleteFlow(@PathVariable String id) {
        RequestActor.requireAdmin();
        flows.deleteFlow(id);
        log("flow.delete", id, null);
        return Map.of("ok", true);
    }

    @PostMapping("/flows/{id}/run")
    public Map<String, Object> runFlow(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        Map<String, Object> b = body == null ? Map.of() : body;
        Map<String, Object> input = new LinkedHashMap<>();
        if (b.get("input") instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) input.put(String.valueOf(e.getKey()), e.getValue());
        }
        if (!(b.get("dryRun") instanceof Boolean dryRun))
            throw new cc.provid.mcp.platform.Problem(400, "BAD_DRY_RUN", "dryRun 必须为布尔值");
        String trigger = dryRun ? "Studio · Dry-Run" : "Studio · Manual";
        var result = flows.run(id, input, dryRun, trigger, (String) b.get("idempotencyKey"), "admin");
        log(dryRun ? "flow.dry_run" : "flow.run", id, Map.of("status", String.valueOf(result.get("status"))));
        return result;
    }

    /* ---------------- Connections ---------------- */

    @GetMapping("/connections")
    public List<Map<String, Object>> listConnections() {
        RequestActor.current();
        return connections.list();
    }

    @PostMapping("/connections")
    public Map<String, Object> createConnection(@RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        var created = connections.create(body == null ? Map.of() : body);
        log("connection.create", String.valueOf(created.get("id")), Map.of("kind", String.valueOf(created.get("kind"))));
        return created;
    }

    @PutMapping("/connections/{id}")
    public Map<String, Object> updateConnection(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        return connections.update(id, body == null ? Map.of() : body);
    }

    @DeleteMapping("/connections/{id}")
    public Map<String, Object> deleteConnection(@PathVariable String id) {
        RequestActor.requireAdmin();
        connections.delete(id);
        log("connection.delete", id, null);
        return Map.of("ok", true);
    }

    @PostMapping("/connections/{id}/test")
    public Map<String, Object> testConnection(@PathVariable String id) {
        RequestActor.requireAdmin();
        return connections.test(id);
    }

    /* ---------------- Executions ---------------- */

    @GetMapping("/executions")
    public List<Map<String, Object>> listExecutions() {
        RequestActor.current();
        return flows.listExecutions();
    }

    @GetMapping("/executions/{id}")
    public Map<String, Object> getExecution(@PathVariable String id) {
        RequestActor.current();
        return flows.executionView(id);
    }

    @PostMapping("/executions/{id}/replay")
    public Map<String, Object> replay(@PathVariable String id) {
        RequestActor.requireAdmin();
        return flows.replay(id);
    }

    /* ---------------- Approvals ---------------- */

    @GetMapping("/approvals")
    public List<Map<String, Object>> listApprovals(@RequestParam(required = false) String status) {
        RequestActor.current();
        return flows.listApprovals(status);
    }

    @PostMapping("/approvals/{id}/resolve")
    public Map<String, Object> resolveApproval(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        String action = body == null || body.get("action") == null ? "" : String.valueOf(body.get("action"));
        var result = flows.resolveApproval(id, action, actor.name());
        log("approval.resolve", id, Map.of("action", action, "status", String.valueOf(result.get("status"))));
        return result;
    }

    /* ---------------- Imports ---------------- */

    @GetMapping("/imports/templates")
    public List<Map<String, Object>> listTemplates() {
        RequestActor.current();
        return imports.listTemplates();
    }

    @PostMapping("/imports/templates")
    public Map<String, Object> createTemplate(@RequestBody(required = false) Map<String, Object> body) {
        RequestActor.requireAdmin();
        var created = imports.createTemplate(body == null ? Map.of() : body);
        log("import_template.create", String.valueOf(created.get("id")), Map.of("name", String.valueOf(created.get("name"))));
        return created;
    }

    @GetMapping("/imports/jobs")
    public List<Map<String, Object>> listImportJobs() {
        RequestActor.current();
        return imports.listJobs();
    }
}
