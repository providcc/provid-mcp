package cc.provid.mcp.api;

import cc.provid.mcp.action.application.FlowService;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.platform.AuditService;
import cc.provid.mcp.platform.AuthService;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.platform.RequestActor;
import cc.provid.mcp.platform.SecurityConfig;
import cc.provid.mcp.platform.SubjectService;
import cc.provid.mcp.platform.TokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class PlatformController {
    private final AuthService auth;
    private final SubjectService subjects;
    private final TokenService tokens;
    private final AuditService audit;
    private final FlowService flows;
    private final StateStore store;
    private final JdbcTemplate jdbc;
    private final String publicUrl;
    private final String client;
    private final String redirect;
    private final long sessionHours;

    public PlatformController(
            AuthService auth, SubjectService subjects, TokenService tokens,
            AuditService audit, FlowService flows, StateStore store, JdbcTemplate jdbc,
            @Value("${provid-mcp.public-url:http://localhost:8080}") String publicUrl,
            @Value("${provid-mcp.client:provid-mcp-local}") String client,
            @Value("${provid-mcp.redirect:}") String redirect,
            @Value("${provid-mcp.session-hours:24}") long sessionHours) {
        this.auth = auth;
        this.subjects = subjects;
        this.tokens = tokens;
        this.audit = audit;
        this.flows = flows;
        this.store = store;
        this.jdbc = jdbc;
        this.publicUrl = publicUrl.replaceFirst("/$", "");
        this.client = client;
        this.redirect = redirect;
        this.sessionHours = sessionHours <= 0 ? 24 : sessionHours;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "app", "provid-mcp", "version", "0.1.0", "state", "ready");
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody(required = false) Map<String, Object> body, HttpServletResponse res) {
        String username = body == null || body.get("username") == null ? "admin" : String.valueOf(body.get("username"));
        String password = body == null || body.get("password") == null ? "" : String.valueOf(body.get("password"));
        String token = auth.login(username, password);
        ResponseCookie cookie = ResponseCookie.from("pm_session", token)
                .httpOnly(true).sameSite("Lax").path("/").maxAge(Duration.ofHours(sessionHours)).build();
        res.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return auth.currentUserView(auth.userForToken(token));
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(HttpServletRequest req, HttpServletResponse res) {
        String token = SecurityConfig.cookie(req, "pm_session");
        auth.logout(token);
        ResponseCookie cookie = ResponseCookie.from("pm_session", "")
                .httpOnly(true).sameSite("Lax").path("/").maxAge(0).build();
        res.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return Map.of("ok", true);
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(HttpServletRequest request) {
        String token = SecurityConfig.cookie(request, "pm_session");
        if (token != null) {
            try {
                return auth.currentUserView(auth.userForToken(token));
            } catch (Problem ignored) {
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", null);
        return out;
    }

    @PostMapping("/auth/password")
    public Map<String, Object> changePassword(@RequestBody(required = false) Map<String, Object> body,
                                              HttpServletResponse res) {
        String current = body == null || body.get("current") == null ? "" : String.valueOf(body.get("current"));
        String next = body == null || body.get("next") == null ? "" : String.valueOf(body.get("next"));
        var user = RequestActor.current();
        auth.changePassword(user.name(), current, next);
        ResponseCookie cookie = ResponseCookie.from("pm_session", "")
                .httpOnly(true).sameSite("Lax").path("/").maxAge(0).build();
        res.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return Map.of("ok", true, "relogin", true);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        RequestActor.current();
        var action = flows.overview();
        Map<String, Object> data = store.readCatalog((s, cat) -> {
            var stats = cat.catalogStats();
            var m = new LinkedHashMap<String, Object>();
            m.put("datasets", stats.getOrDefault("releases", 0));
            m.put("publishedDatasets", stats.getOrDefault("published", 0));
            m.put("metrics", stats.getOrDefault("metrics", 0));
            m.put("sources", s.sources.size());
            m.put("principals", s.principals.size());
            m.put("bindings", s.bindings.size());
            m.put("directories", s.directories.size());
            return m;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.putAll(data);
        out.put("subjects", count("SELECT COUNT(*) FROM subjects"));
        out.put("users", count("SELECT COUNT(*) FROM users WHERE enabled=1"));
        out.put("keys", count("SELECT COUNT(*) FROM api_keys WHERE revoked=0"));
        out.put("flows", action.getOrDefault("flows", 0));
        out.put("publishedFlows", action.getOrDefault("published", 0));
        out.put("mcpTools", action.getOrDefault("mcpTools", 0));
        out.put("connections", action.getOrDefault("connections", 0));
        out.put("pendingApprovals", action.getOrDefault("pendingApprovals", 0));
        out.put("executions", action.getOrDefault("executions", 0));
        out.put("importJobs", action.getOrDefault("importJobs", 0));
        out.put("importTemplates", count("SELECT COUNT(*) FROM import_templates"));
        out.put("reconcile", count("SELECT COUNT(*) FROM executions WHERE status='RECONCILE'"));
        return out;
    }

    private long count(String sql) {
        Number n = jdbc.queryForObject(sql, Number.class);
        return n == null ? 0 : n.longValue();
    }

    @GetMapping("/mcp/meta")
    public Map<String, Object> mcpMeta() {
        RequestActor.current();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("baseUrl", publicUrl);
        m.put("mcpUrl", publicUrl + "/mcp");
        m.put("oauthEnabled", !redirect.isBlank());
        m.put("clientId", client);
        m.put("redirectUri", redirect);
        m.put("issuer", publicUrl);
        m.put("resource", publicUrl + "/mcp");
        m.put("authorizationEndpoint", publicUrl + "/oauth/authorize");
        m.put("tokenEndpoint", publicUrl + "/oauth/token");
        m.put("revocationEndpoint", publicUrl + "/oauth/revoke");
        m.put("protectedResourceMetadata", publicUrl + "/.well-known/oauth-protected-resource/mcp");
        m.put("transport", "Streamable HTTP");
        m.put("version", "0.1.0");
        m.put("scopes", List.of("mcp:read", "mcp:sql", "mcp:write"));
        List<Map<String, Object>> tools = new ArrayList<>();
        for (var spec : McpTools.ALL) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("name", spec.tool().name());
            t.put("domain", spec.domain());
            t.put("scopes", spec.scopes());
            t.put("description", spec.tool().description());
            tools.add(t);
        }
        m.put("tools", tools);
        return m;
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> auditLogs(@RequestParam(defaultValue = "200") int limit) {
        RequestActor.current();
        return audit.list(limit);
    }

    /* ---------------- Console users ---------------- */

    @GetMapping("/users")
    public List<Map<String, Object>> users() {
        RequestActor.current();
        return auth.listUsers();
    }

    @PostMapping("/users")
    public Map<String, Object> createUser(@RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        var created = auth.createUser(actor.name(), body == null ? Map.of() : body);
        audit.record(actor.name(), "USER", actor.name(), "GOVERNANCE", "user.create",
                String.valueOf(created.get("name")), "OK", Map.of("role", created.get("role")), "console", 0);
        return created;
    }

    @PatchMapping("/users/{name}")
    public Map<String, Object> updateUser(@PathVariable String name,
                                          @RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        boolean enabled = body != null && Boolean.parseBoolean(String.valueOf(body.getOrDefault("enabled", "true")));
        var updated = auth.setEnabled(actor.name(), name, enabled);
        audit.record(actor.name(), "USER", actor.name(), "GOVERNANCE", enabled ? "user.enable" : "user.disable",
                name, "OK", Map.of("enabled", enabled), "console", 0);
        return updated;
    }

    /* ---------------- Subjects ---------------- */

    @GetMapping("/subjects")
    public List<Map<String, Object>> subjects() {
        RequestActor.current();
        return subjects.list();
    }

    @GetMapping("/subjects/{name}")
    public Map<String, Object> subject(@PathVariable String name) {
        RequestActor.current();
        return subjects.get(name);
    }

    @PostMapping("/subjects")
    public Map<String, Object> createSubject(@RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        var created = subjects.create(body == null ? Map.of() : body);
        audit.record(actor.name(), "USER", String.valueOf(created.get("name")), "GOVERNANCE", "subject.create",
                String.valueOf(created.get("name")), "OK", null, "console", 0);
        return created;
    }

    @PutMapping("/subjects/{name}")
    public Map<String, Object> updateSubject(@PathVariable String name,
                                             @RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        var updated = subjects.update(name, body == null ? Map.of() : body);
        audit.record(actor.name(), "USER", name, "GOVERNANCE", "subject.update",
                name, "OK", Map.of("enabled", updated.get("enabled")), "console", 0);
        return updated;
    }

    @DeleteMapping("/subjects/{name}")
    public Map<String, Object> deleteSubject(@PathVariable String name) {
        var actor = RequestActor.requireAdmin();
        subjects.update(name, Map.of("enabled", false));
        audit.record(actor.name(), "USER", name, "GOVERNANCE", "subject.disable",
                name, "OK", null, "console", 0);
        return Map.of("ok", true);
    }

    /* ---------------- Personal keys ---------------- */

    @GetMapping("/keys")
    public List<Map<String, Object>> keys() {
        RequestActor.current();
        return tokens.listKeys();
    }

    @PostMapping("/keys")
    public Map<String, Object> createKey(@RequestBody(required = false) Map<String, Object> body) {
        var actor = RequestActor.requireAdmin();
        var created = tokens.createKey(body == null ? Map.of() : body);
        var record = (Map<?, ?>) created.get("record");
        audit.record(actor.name(), "USER", String.valueOf(record.get("subject")), "GOVERNANCE", "key.create",
                String.valueOf(record.get("id")), "OK", Map.of("scopes", record.get("scopes")), "console", 0);
        return created;
    }

    @DeleteMapping("/keys/{id}")
    public Map<String, Object> revokeKey(@PathVariable String id) {
        var actor = RequestActor.requireAdmin();
        tokens.revokeKey(id);
        audit.record(actor.name(), "USER", actor.name(), "GOVERNANCE", "key.revoke",
                id, "OK", null, "console", 0);
        return Map.of("ok", true);
    }
}
