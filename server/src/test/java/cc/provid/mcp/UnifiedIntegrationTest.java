package cc.provid.mcp;

import cc.provid.mcp.action.application.AttachmentReader;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class UnifiedIntegrationTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class FileFixture {
        @Bean
        @Primary
        AttachmentReader fixture() {
            return new AttachmentReader("files.example.org") {
                @Override
                public Attachment read(Map<String, Object> file) {
                    String url = String.valueOf(file.get("download_url"));
                    boolean xlsx = url.endsWith(".xlsx") || url.endsWith("/xlsx");
                    boolean xls = url.endsWith(".xls") || url.endsWith("/xls");
                    if (xlsx || xls) {
                        try (Workbook wb = xlsx ? new XSSFWorkbook() : new HSSFWorkbook();
                             var out = new ByteArrayOutputStream()) {
                            var sheet = wb.createSheet();
                            var header = sheet.createRow(0);
                            header.createCell(0).setCellValue("code");
                            header.createCell(1).setCellValue("amount");
                            header.createCell(2).setCellValue("startDate");
                            var row = sheet.createRow(1);
                            row.createCell(0).setCellValue("B002");
                            row.createCell(1).setCellValue(55);
                            wb.write(out);
                            return new Attachment(xlsx ? "test.xlsx" : "test.xls", out.toByteArray());
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    }
                    return new Attachment("test.csv",
                            "code,amount,startDate\nA001,120.5,2026-12-01\nA002,not-a-number,2026-13-40\n,50,2026-12-02\n"
                                    .getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String CLIENT = "client_id=provid-mcp-local&resource=http://localhost:8080/mcp";

    @LocalServerPort int port;
    private static Path dbFile;

    static {
        try {
            dbFile = Files.createTempFile("provid-mcp-test-", ".db");
            Files.deleteIfExists(dbFile);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + dbFile.toAbsolutePath());
        registry.add("provid-mcp.db-path", () -> dbFile.toAbsolutePath().toString());
        registry.add("provid-mcp.admin-password", () -> "test-admin-password-123");
        registry.add("provid-mcp.master-key", () -> "test-master-key-0123456789-0123456789");
        registry.add("provid-mcp.redirect", () -> "http://localhost:8080/callback");
        registry.add("provid-mcp.client", () -> "provid-mcp-local");
        registry.add("provid-mcp.demo", () -> "false");
        registry.add("provid-mcp.public-url", () -> "http://localhost:8080");
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient admin = HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .connectTimeout(Duration.ofSeconds(10)).build();
    private final HttpClient external = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    private String testerKey, customFlowId, importTemplateId, importerKey;

    private record Resp(int status, String body) {}

    private Resp call(HttpClient client, String method, String path, Object body, String bearer,
                      String contentType, String accept) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(25));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (contentType != null) b.header("Content-Type", contentType);
        if (accept != null) b.header("Accept", accept);
        if (body != null) {
            String payload = body instanceof String s ? s : json.writeValueAsString(body);
            b.method(method, HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(resp.statusCode(), resp.body());
    }

    private JsonNode parse(Resp r) throws Exception {
        return json.readTree(r.body());
    }

    private JsonNode mcp(String key, String method, Map<String, Object> params) throws Exception {
        var response = call(external, "POST", "/mcp",
                Map.of("jsonrpc", "2.0", "id", 7, "method", method, "params", params),
                key, "application/json", "application/json, text/event-stream");
        assertEquals(200, response.status());
        return parse(response).path("result");
    }

    private JsonNode tool(String key, String name, Map<String, ?> arguments) throws Exception {
        var result = mcp(key, "tools/call", Map.of("name", name, "arguments", arguments));
        return result.path("structuredContent");
    }

    private String createSubjectKey(String subject, List<String> scopes) throws Exception {
        Resp subjectResp = call(admin, "POST", "/api/subjects", Map.of("name", subject, "description", "test"), null, "application/json", null);
        assertTrue(subjectResp.status() == 200 || subjectResp.status() == 409, subjectResp.body());
        Resp key = call(admin, "POST", "/api/keys", Map.of("name", subject + " key", "subject", subject, "scopes", scopes),
                null, "application/json", null);
        assertEquals(200, key.status(), key.body());
        return parse(key).path("key").asText();
    }

    private String consent(String key, String scope) throws Exception {
        var params = Map.of("client_id", "provid-mcp-local", "resource", "http://localhost:8080/mcp",
                "redirect_uri", "http://localhost:8080/callback", "state", "check", "scope", scope,
                "response_type", "code", "code_challenge_method", "S256", "approve", "yes",
                "code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
        var response = call(external, "POST", "/oauth/authorize", params, key, "application/json", null);
        assertEquals(200, response.status(), response.body());
        var url = parse(response).get("location").asText();
        assertTrue(url.endsWith("&state=check"));
        return CLIENT + "&grant_type=authorization_code&redirect_uri=http://localhost:8080/callback&code="
                + url.split("code=")[1].split("&")[0] + "&code_verifier=";
    }

    private JsonNode exchange(String form) throws Exception {
        return parse(call(external, "POST", "/oauth/token", form, null, FORM, null));
    }

    @Test
    @Order(1)
    void authPlatformAndToolCatalog() throws Exception {
        Resp health = call(external, "GET", "/api/health", null, null, null, null);
        assertEquals(200, health.status());
        assertEquals("provid-mcp", parse(health).path("app").asText());
        assertEquals("0.1.0", parse(health).path("version").asText());

        assertEquals(401, call(admin, "POST", "/api/auth/login", Map.of("username", "admin", "password", "wrong-password"),
                null, "application/json", null).status());
        assertEquals(401, call(admin, "GET", "/api/overview", null, null, null, null).status());
        assertEquals(200, call(admin, "POST", "/api/auth/login",
                Map.of("username", "admin", "password", "test-admin-password-123"), null, "application/json", null).status());
        assertEquals(200, call(admin, "GET", "/api/auth/me", null, null, null, null).status());
        assertEquals(1, parse(call(admin, "GET", "/api/users", null, null, null, null)).size());

        Resp metaResp = call(admin, "GET", "/api/mcp/meta", null, null, null, null);
        assertEquals(200, metaResp.status());
        JsonNode meta = parse(metaResp);
        assertEquals(16, meta.path("tools").size());
        Map<String, Integer> domainCounts = new HashMap<>();
        for (JsonNode t : meta.path("tools")) domainCounts.merge(t.path("domain").asText(), 1, Integer::sum);
        assertEquals(7, domainCounts.get("data"));
        assertEquals(5, domainCounts.get("action"));
        assertEquals(4, domainCounts.get("import"));
        assertEquals("http://localhost:8080/mcp", meta.path("mcpUrl").asText());
        assertTrue(meta.path("oauthEnabled").asBoolean());

        assertEquals(404, call(external, "GET", "/openapi.json", null, null, null, null).status());
        assertEquals(404, call(external, "POST", "/v1/actions/test", Map.of(), null, "application/json", null).status());

        Resp created = call(admin, "POST", "/api/subjects", Map.of("name", "tester", "description", "测试主体"),
                null, "application/json", null);
        assertEquals(200, created.status(), created.body());
        assertEquals("tester", parse(created).path("name").asText());

        Resp createdUser = call(admin, "POST", "/api/users", Map.of("name", "auditor", "password", "auditor-password-123", "role", "AUDITOR"),
                null, "application/json", null);
        assertEquals(200, createdUser.status(), createdUser.body());
        HttpClient nonAdmin = HttpClient.newBuilder().cookieHandler(new CookieManager())
                .connectTimeout(Duration.ofSeconds(10)).build();
        assertEquals(200, call(nonAdmin, "POST", "/api/auth/login",
                Map.of("username", "auditor", "password", "auditor-password-123"), null, "application/json", null).status());
        assertEquals(403, call(nonAdmin, "POST", "/api/subjects", Map.of("name", "blocked"),
                null, "application/json", null).status());
        assertEquals(200, call(admin, "PATCH", "/api/users/auditor", Map.of("enabled", false),
                null, "application/json", null).status());
        assertEquals(401, call(nonAdmin, "POST", "/api/auth/login",
                Map.of("username", "auditor", "password", "auditor-password-123"), null, "application/json", null).status());
    }

    @Test
    @Order(2)
    void actionFlowApprovalAndPermissions() throws Exception {
        Resp created = call(admin, "POST", "/api/action/flows", Map.of("name", "测试审批流", "template", "blank"),
                null, "application/json", null);
        assertEquals(200, created.status(), created.body());
        customFlowId = parse(created).path("id").asText();

        JsonNode dsl = json.readTree("""
                {
                  "version":"1.0","id":"test-approve-flow","name":"测试审批流","description":"test","tags":[],
                  "exposure":{"mcp":{"enabled":true,"toolName":"test_approve_action","description":"测试审批","riskTier":"high_risk",
                      "dryRunSupported":true,"idempotencyKeyExpr":"input.requestId","auth":"bearer"}},
                  "nodes":[
                    {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","position":{"x":0,"y":0},
                     "config":{"toolName":"test_approve_action","inputSchema":{"type":"object","required":["requestId","value"],
                       "properties":{"requestId":{"type":"string"},"value":{"type":"number"}}}}},
                    {"id":"approve","category":"control","kind":"approval","label":"人工确认","position":{"x":300,"y":0},
                     "config":{"message":"确认写入 {{input.value}}"}},
                    {"id":"out","category":"transform","kind":"mapping","label":"输出映射","position":{"x":600,"y":0},
                     "config":{"mappings":{"written":"{{input.value}}","ok":"yes"}}}
                  ],
                  "edges":[{"id":"e1","source":"entry","target":"approve"},{"id":"e2","source":"approve","target":"out","label":"已批准"}]
                }
                """);
        Resp updated = call(admin, "PUT", "/api/action/flows/" + customFlowId, Map.of("dsl", dsl, "status", "PUBLISHED"),
                null, "application/json", null);
        assertEquals(200, updated.status(), updated.body());
        assertEquals("test_approve_action", parse(updated).path("toolName").asText());

        // publish without approval gate must be rejected for high risk
        Resp other = call(admin, "POST", "/api/action/flows", Map.of("name", "无审批高风险"), null, "application/json", null);
        String otherId = parse(other).path("id").asText();
        ObjectNode bad = (ObjectNode) json.readTree("""
                {"version":"1.0","name":"bad","nodes":[{"id":"in","category":"trigger","kind":"mcp_action","label":"in","config":{}},
                 {"id":"write","category":"connector","kind":"http","label":"write","config":{"connectionId":"c","method":"POST"}}],
                 "edges":[{"source":"in","target":"write"}],
                 "exposure":{"mcp":{"enabled":true,"toolName":"bad_action","riskTier":"high_risk"}}}
                """);
        assertEquals(422, call(admin, "PUT", "/api/action/flows/" + otherId, Map.of("dsl", bad, "status", "PUBLISHED"),
                null, "application/json", null).status());

        // grant flow to tester and issue full scoped key
        Resp grant = call(admin, "PUT", "/api/subjects/tester",
                Map.of("flows", List.of(Map.of("flowId", customFlowId, "preview", true, "execute", true)), "templates", List.of()),
                null, "application/json", null);
        assertEquals(200, grant.status(), grant.body());
        testerKey = createSubjectKey("tester", List.of("mcp:read", "mcp:sql", "mcp:write"));

        Resp list = call(external, "POST", "/mcp",
                Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list", "params", Map.of()),
                testerKey, "application/json", "application/json, text/event-stream");
        JsonNode tools = parse(list).path("result").path("tools");
        assertEquals(16, tools.size());
        JsonNode previewImport = null;
        for (JsonNode t : tools) if ("preview_import".equals(t.path("name").asText())) previewImport = t;
        assertNotNull(previewImport);
        assertEquals("file", previewImport.at("/_meta/openai~1fileParams/0").asText());
        assertEquals(2, previewImport.at("/inputSchema/properties/file/required").size());

        JsonNode actions = tool(testerKey, "list_actions", Map.of());
        assertTrue(actions.path("ok").asBoolean());
        assertEquals(1, actions.path("count").asInt());

        JsonNode invalid = tool(testerKey, "validate_or_dry_run",
                Map.of("action", "test_approve_action", "input", Map.of("requestId", "r_missing")));
        assertFalse(invalid.path("ok").asBoolean());
        assertEquals("validation", invalid.path("stage").asText());

        JsonNode dry = tool(testerKey, "validate_or_dry_run",
                Map.of("action", "test_approve_action", "input", Map.of("requestId", "req_appr_1", "value", 123)));
        assertTrue(dry.path("ok").asBoolean(), dry.toString());
        assertTrue(dry.path("approvalRequired").asBoolean());

        var payload = Map.of("action", "test_approve_action", "idempotencyKey", "idem-key-1",
                "input", Map.of("requestId", "req_appr_1", "value", 123));
        JsonNode first = tool(testerKey, "execute_action", payload);
        assertTrue(first.path("ok").asBoolean(), first.toString());
        assertEquals("WAITING_APPROVAL", first.path("status").asText());
        String executionId = first.path("executionId").asText();
        String approvalId = first.path("approvalId").asText();

        JsonNode replay = tool(testerKey, "execute_action", payload);
        assertTrue(replay.path("idempotentReplay").asBoolean(), replay.toString());
        assertEquals(executionId, replay.path("executionId").asText());

        Resp resolved = call(admin, "POST", "/api/action/approvals/" + approvalId + "/resolve",
                Map.of("action", "approved"), null, "application/json", null);
        assertEquals(200, resolved.status(), resolved.body());
        JsonNode resolvedJson = parse(resolved);
        assertEquals("SUCCESS", resolvedJson.path("status").asText());
        assertEquals(123, resolvedJson.path("output").path("written").asInt());
        assertEquals("yes", resolvedJson.path("output").path("ok").asText());
        assertEquals(3, resolvedJson.path("steps").size());

        assertEquals("SUCCESS", tool(testerKey, "get_execution_status", Map.of("executionId", executionId)).path("status").asText());
        JsonNode done = tool(testerKey, "execute_action", payload);
        assertTrue(done.path("idempotentReplay").asBoolean());
        assertEquals("SUCCESS", done.path("status").asText());

        // read-only scope cannot execute; preview-only grant cannot execute
        String readKey = createSubjectKey("tester", List.of("mcp:read"));
        assertEquals("INSUFFICIENT_SCOPE", tool(readKey, "execute_action", Map.of("action", "test_approve_action",
                "input", Map.of("requestId", "read-only", "value", 1), "idempotencyKey", "read-only")).path("error").asText());

        String bobKey = createSubjectKey("bob", List.of("mcp:read", "mcp:write"));
        call(admin, "PUT", "/api/subjects/bob",
                Map.of("flows", List.of(Map.of("flowId", customFlowId, "preview", true, "execute", false)), "templates", List.of()),
                null, "application/json", null);
        assertEquals("ACTION_DENIED", tool(bobKey, "execute_action", Map.of("action", "test_approve_action",
                "input", Map.of("requestId", "bob-1", "value", 1), "idempotencyKey", "bob-1")).path("error").asText());

        // data tool with no data binding returns a structured domain error, not a crash
        JsonNode data = tool(testerKey, "list_databases", Map.of());
        assertTrue(data.has("error"));
        assertEquals("NO_DATA_SOURCE", data.path("error").asText());

        // revoking a key blocks subsequent MCP calls immediately
        Resp revokable = call(admin, "POST", "/api/keys", Map.of("name", "revoke me", "subject", "tester",
                "scopes", List.of("mcp:read")), null, "application/json", null);
        String raw = parse(revokable).path("key").asText();
        assertEquals(200, call(external, "POST", "/mcp", Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list", "params", Map.of()),
                raw, "application/json", "application/json, text/event-stream").status());
        call(admin, "DELETE", "/api/keys/" + parse(revokable).path("record").path("id").asText(), null, null, "application/json", null);
        assertEquals(401, call(external, "POST", "/mcp", Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list", "params", Map.of()),
                raw, "application/json", "application/json, text/event-stream").status());
    }

    @Test
    @Order(3)
    void fileImportViaMcp() throws Exception {
        Resp createdTpl = call(admin, "POST", "/api/action/imports/templates",
                Map.of("name", "测试导入模板", "description", "csv test",
                        "columns", List.of(
                                Map.of("name", "code", "label", "编码", "required", true, "type", "string"),
                                Map.of("name", "amount", "label", "金额", "required", true, "type", "number"),
                                Map.of("name", "startDate", "label", "日期", "required", false, "type", "date"))),
                null, "application/json", null);
        assertEquals(200, createdTpl.status(), createdTpl.body());
        importTemplateId = parse(createdTpl).path("id").asText();

        createSubjectKey("importer", List.of("mcp:read", "mcp:write"));
        call(admin, "PUT", "/api/subjects/importer",
                Map.of("flows", List.of(), "templates", List.of(Map.of("templateId", importTemplateId, "preview", true, "commit", true))),
                null, "application/json", null);
        Resp keyResp = call(admin, "POST", "/api/keys", Map.of("name", "importer key 2", "subject", "importer",
                "scopes", List.of("mcp:read", "mcp:write")), null, "application/json", null);
        importerKey = parse(keyResp).path("key").asText();

        assertEquals(1, tool(importerKey, "list_import_templates", Map.of()).path("templates").size());
        assertEquals(404, call(admin, "POST", "/api/action/imports/preview", Map.of(), null, "application/json", null).status());
        assertEquals(404, call(admin, "POST", "/api/action/imports/commit", Map.of(), null, "application/json", null).status());

        var file = Map.of("file_id", "file-1", "download_url", "https://files.example.org/test.csv", "file_name", "test.csv",
                "mime_type", "text/csv");
        JsonNode preview = tool(importerKey, "preview_import", Map.of("templateId", importTemplateId, "file", file));
        assertEquals(3, preview.path("totalRows").asInt(), preview.toString());
        assertEquals(1, preview.path("validRows").asInt());
        assertEquals(2, preview.path("errorRows").asInt());
        assertEquals("A001", preview.path("previewRows").get(0).path("code").asText());
        String previewId = preview.path("previewId").asText();

        for (String extension : List.of("xls", "xlsx")) {
            var spreadsheet = Map.of("file_id", "file-2", "download_url", "https://files.example.org/" + extension,
                    "file_name", "test." + extension, "mime_type", "application/octet-stream");
            JsonNode parsed = tool(importerKey, "preview_import", Map.of("file", spreadsheet, "templateId", importTemplateId));
            assertEquals("B002", parsed.at("/previewRows/0/code").asText(), parsed.toString());
            assertEquals(55, parsed.at("/previewRows/0/amount").asInt());
        }

        String otherKey = createSubjectKey("other", List.of("mcp:read", "mcp:write"));
        call(admin, "PUT", "/api/subjects/other",
                Map.of("templates", List.of(Map.of("templateId", importTemplateId, "preview", true, "commit", true))),
                null, "application/json", null);
        otherKey = parse(call(admin, "POST", "/api/keys", Map.of("name", "other key", "subject", "other",
                "scopes", List.of("mcp:read", "mcp:write")), null, "application/json", null)).path("key").asText();

        assertEquals("CONFIRM_REQUIRED", tool(importerKey, "commit_import",
                Map.of("previewId", previewId, "confirm", false)).path("error").asText());
        assertEquals("PREVIEW_EXPIRED", tool(otherKey, "commit_import",
                Map.of("previewId", previewId, "confirm", true)).path("error").asText());
        JsonNode job = tool(importerKey, "commit_import", Map.of("previewId", previewId, "confirm", true));
        assertEquals("COMPLETED", job.path("status").asText(), job.toString());
        assertEquals(1, job.path("validRows").asInt());
        assertEquals(2, job.path("errorRows").asInt());
        assertEquals(job, tool(importerKey, "commit_import", Map.of("previewId", previewId, "confirm", true)));
        assertEquals(job, tool(importerKey, "get_import_status", Map.of("jobId", job.path("jobId").asText())));
        assertEquals("JOB_NOT_FOUND", tool(otherKey, "get_import_status",
                Map.of("jobId", job.path("jobId").asText())).path("error").asText());

        Resp jobs = call(admin, "GET", "/api/action/imports/jobs", null, null, null, null);
        assertEquals(200, jobs.status());
        assertTrue(parse(jobs).size() >= 1);
    }

    @Test
    @Order(4)
    void oauthDelegationScopesAndRevocation() throws Exception {
        var challenge = external.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, challenge.statusCode());
        assertTrue(challenge.headers().firstValue("WWW-Authenticate").orElseThrow()
                .contains("/.well-known/oauth-protected-resource/mcp"));

        var metadata = parse(call(external, "GET", "/.well-known/oauth-protected-resource/mcp", null, null, null, null));
        assertEquals("http://localhost:8080/mcp", metadata.path("resource").asText());
        assertTrue(metadata.path("scopes_supported").toString().contains("mcp:write"));
        var discovery = parse(call(external, "GET", "/.well-known/oauth-authorization-server", null, null, null, null));
        assertEquals("http://localhost:8080/oauth/authorize", discovery.path("authorization_endpoint").asText());
        assertEquals(302, call(external, "GET",
                "/oauth/authorize?client_id=provid-mcp-local&resource=http%3A%2F%2Flocalhost%3A8080%2Fmcp&redirect_uri=http%3A%2F%2Flocalhost%3A8080%2Fcallback&state=x&scope=mcp%3Aread&response_type=code&code_challenge_method=S256&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                null, null, null, null).status());

        String form = consent(testerKey, "mcp:read");
        assertEquals("invalid_target", exchange(form.replace("8080/mcp", "8080/other") + VERIFIER).path("error").asText());
        assertEquals("invalid_grant", exchange(form + "X".repeat(43)).path("error").asText());
        var pair = exchange(form + VERIFIER);
        assertEquals("mcp:read", pair.path("scope").asText());
        assertEquals("invalid_grant", exchange(form + VERIFIER).path("error").asText());
        String access = pair.path("access_token").asText();
        assertEquals(16, mcp(access, "tools/list", Map.of()).path("tools").size());
        assertEquals("INSUFFICIENT_SCOPE", tool(access, "execute_action", Map.of("action", "test_approve_action",
                "input", Map.of("requestId", "oauth-read", "value", 1), "idempotencyKey", "oauth-read")).path("error").asText());

        String refresh = CLIENT + "&grant_type=refresh_token&refresh_token=" + pair.path("refresh_token").asText();
        var next = exchange(refresh);
        assertEquals("mcp:read", next.path("scope").asText());
        assertEquals("invalid_grant", exchange(refresh).path("error").asText());
        assertEquals(401, call(external, "POST", "/mcp", Map.of(), next.path("access_token").asText(),
                "application/json", null).status());

        var write = exchange(consent(testerKey, "mcp:read mcp:write") + VERIFIER);
        String bearer = write.path("access_token").asText();
        assertEquals("WAITING_APPROVAL", tool(bearer, "execute_action", Map.of("action", "test_approve_action",
                "input", Map.of("requestId", "oauth-review", "value", 8), "idempotencyKey", "oauth-review")).path("status").asText());
        assertEquals(200, call(external, "POST", "/oauth/revoke", "token=" + bearer, null, FORM, null).status());
        assertEquals(401, call(external, "POST", "/mcp", Map.of(), bearer, "application/json", null).status());
        assertEquals("invalid_grant", exchange(CLIENT + "&grant_type=refresh_token&refresh_token="
                + write.path("refresh_token").asText()).path("error").asText());

        String readOnlyKey = createSubjectKey("reader", List.of("mcp:read"));
        var denied = call(external, "POST", "/oauth/authorize", Map.of("client_id", "provid-mcp-local",
                "resource", "http://localhost:8080/mcp", "redirect_uri", "http://localhost:8080/callback",
                "state", "x", "scope", "mcp:read mcp:write", "response_type", "code",
                "code_challenge_method", "S256", "approve", "yes",
                "code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"), readOnlyKey, "application/json", null);
        assertEquals(400, denied.status());
        assertEquals("invalid_scope", parse(denied).path("error").asText());
    }

    @Test
    @Order(5)
    void auditAndAttachmentOrigin() throws Exception {
        Resp audit = call(admin, "GET", "/api/audit?limit=200", null, null, null, null);
        assertEquals(200, audit.status());
        String body = audit.body();
        assertTrue(body.contains("key.create"));
        assertTrue(body.contains("subject.create"));
        assertTrue(body.contains("execute_action") || body.contains("approve"));

        var reader = new AttachmentReader("files.example.org") {
            @Override public byte[] download(URI u) { return new byte[] {'P', 'K'}; }
        };
        for (String url : List.of("https://other.example.org/file", "http://files.example.org/test",
                "https://files.example.org:9000/file"))
            assertThrows(Problem.class, () -> reader.read(Map.of("file_id", "a", "download_url", url)));
        assertEquals("附件.xlsx", reader.read(Map.of("file_id", "a", "download_url", "https://files.example.org/f")).name());
    }
}
