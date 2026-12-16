package cc.provid.mcp;

import cc.provid.mcp.data.application.DataActors;
import cc.provid.mcp.data.application.Queries;
import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DataDomainIntegrationTest {
    @org.springframework.boot.test.context.TestConfiguration
    static class FakeWarehouseConfig {
        @Bean
        @Primary
        WarehouseAdapter fakeWarehouse() {
            return new WarehouseAdapter() {
                @Override
                public Page execute(Access access, QueryPlan plan) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("order_id", "ORD-1");
                    row.put("region", "east");
                    row.put("amount", 12.5);
                    row.put("total_amount", 12.5);
                    return new Page(List.of(row), "batch-1");
                }

                @Override
                public Map<String, Object> inspect(StateStore.Source src, String login, String password) {
                    return Map.of("tables", List.of());
                }

                @Override
                public Map<String, Object> lineage(StateStore.Source src, String login, String password, String db) {
                    return Map.of("nodes", List.of(), "edges", List.of());
                }

                @Override
                public void verify(Access access) {
                }

                @Override
                public Map<String, Integer> stats() {
                    return Map.of();
                }

                @Override
                public void cancel(String user) {
                }

                @Override
                public void invalidate(String service, String principal) {
                }
            };
        }
    }

    @LocalServerPort int port;
    private static Path dbFile;

    static {
        try {
            dbFile = Files.createTempFile("provid-mcp-data-test-", ".db");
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
        registry.add("provid-mcp.public-url", () -> "http://localhost:8080");
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient admin = HttpClient.newBuilder()
            .cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(10)).build();
    private final HttpClient external = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private String apiKey;
    private String sourceReceipt;

    @Autowired Queries queries;
    @Autowired StateStore store;
    @Autowired DataActors actors;
    @Autowired JdbcTemplate jdbc;
    @Autowired WarehouseAdapter warehouse;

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

    private JsonNode tool(String key, String name, Map<String, ?> arguments) throws Exception {
        var response = call(external, "POST", "/mcp",
                Map.of("jsonrpc", "2.0", "id", 9, "method", "tools/call",
                        "params", Map.of("name", name, "arguments", arguments)),
                key, "application/json", "application/json, text/event-stream");
        assertEquals(200, response.status(), response.body());
        return parse(response).at("/result/structuredContent");
    }

    @Test
    @Order(1)
    void configureDataDomainThroughUnifiedConsole() throws Exception {
        assertEquals(200, call(admin, "POST", "/api/auth/login",
                Map.of("username", "admin", "password", "test-admin-password-123"), null, "application/json", null).status());
        assertEquals(200, call(admin, "POST", "/api/subjects", Map.of("name", "alice", "description", "data test"),
                null, "application/json", null).status());
        Resp key = call(admin, "POST", "/api/keys", Map.of("name", "alice data key", "subject", "alice",
                "scopes", List.of("mcp:read", "mcp:sql")), null, "application/json", null);
        assertEquals(200, key.status(), key.body());
        apiKey = parse(key).path("key").asText();

        Resp source = call(admin, "PUT", "/api/data/sources/pg",
                Map.of("kind", "postgres", "host", "127.0.0.1", "port", 5432, "database", "demo", "version", 0),
                null, "application/json", null);
        assertEquals(200, source.status(), source.body());

        Resp principal = call(admin, "PUT", "/api/data/principals/east_reader",
                Map.of("service", "pg", "login", "reader", "password", "reader-password", "region", "east",
                        "detail", true, "version", 0, "scopes", Map.of(), "compat", false),
                null, "application/json", null);
        assertEquals(200, principal.status(), principal.body());

        var metric = new LinkedHashMap<String, Object>();
        metric.put("id", "total_amount");
        metric.put("name", "总金额");
        metric.put("function", "sum");
        metric.put("field", "amount");
        metric.put("grain", "undated");
        var release = new LinkedHashMap<String, Object>();
        release.put("service", "pg");
        release.put("dataset", "demo.orders");
        release.put("namespace", "demo");
        release.put("table", "orders");
        release.put("columns", List.of("region", "order_id", "amount"));
        release.put("version", 0);
        release.put("published", true);
        release.put("metrics", List.of(metric));
        release.put("primaryKey", "order_id");
        release.put("dataVersion", "v1");
        release.put("upstreams", List.of());
        release.put("comments", Map.of());
        Resp published = call(admin, "PUT", "/api/data/releases/pg", release, null, "application/json", null);
        assertEquals(200, published.status(), published.body());

        Resp binding = call(admin, "PUT", "/api/data/bindings",
                Map.of("user", "alice", "service", "pg", "principal", "east_reader", "datasets", List.of("demo.orders")),
                null, "application/json", null);
        assertEquals(200, binding.status(), binding.body());

        JsonNode state = parse(call(admin, "GET", "/api/data/state", null, null, null, null));
        assertEquals("east_reader", state.path("bindings").path("alice/pg").asText());
        assertEquals("postgres", state.path("sources").path("pg").path("kind").asText());
    }

    @Test
    @Order(2)
    void dataToolsUseUnifiedCallerAndPersistentSourceReceipt() throws Exception {
        JsonNode search = tool(apiKey, "search_datasets", Map.of("query", "orders"));
        assertEquals(1, search.path("total").asInt(), search.toString());
        JsonNode describe = tool(apiKey, "describe_dataset", Map.of("serviceId", "pg", "dataset_id", "demo.orders"));
        assertEquals("demo.orders", describe.path("dataset_id").asText());
        assertTrue(describe.path("allowSelect").asBoolean());
        assertEquals("native_rls", describe.path("isolation_mode").asText());

        JsonNode select = tool(apiKey, "run_select", Map.of(
                "serviceId", "pg", "db", "demo", "sql", "SELECT order_id, region, amount FROM demo.orders"));
        assertFalse(select.has("error"), select.toString());
        assertEquals(1, select.path("rows").size());
        assertEquals("ORD-1", select.path("rows").get(0).path("order_id").asText());
        assertEquals("v1", select.path("data_version").asText());
        sourceReceipt = select.path("sourceRequestId").asText();
        assertFalse(sourceReceipt.isBlank(), "单行完整明细查询应签发来源回执");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM query_receipts WHERE trace_id=?",
                Integer.class, sourceReceipt));

        assertTrue(queries.verifyReceipt(sourceReceipt, "alice", "pg", "demo.orders", "order_id", "ORD-1"));
        assertFalse(queries.verifyReceipt(sourceReceipt, "alice", "pg", "demo.orders", "order_id", "ORD-2"));
        assertFalse(queries.verifyReceipt(sourceReceipt, "bob", "pg", "demo.orders", "order_id", "ORD-1"));
        assertFalse(queries.verifyReceipt(sourceReceipt, "alice", "pg", "demo.orders", "region", "west"));

        // A fresh Queries instance has no in-memory receipt state; persistence comes from SQLite.
        Queries restarted = new Queries(store, warehouse, json, jdbc, actors);
        assertTrue(restarted.verifyReceipt(sourceReceipt, "alice", "pg", "demo.orders", "order_id", "ORD-1"));

        JsonNode metrics = tool(apiKey, "query_metrics", Map.of(
                "serviceId", "pg", "dataset_id", "demo.orders", "metric_ids", List.of("total_amount")));
        assertFalse(metrics.has("error"), metrics.toString());
        assertEquals(1, metrics.path("rows").size());
        assertTrue(metrics.path("metric_definitions").isArray());
    }

    @Test
    @Order(3)
    void readOnlyScopeCannotRunSelect() throws Exception {
        Resp key = call(admin, "POST", "/api/keys", Map.of("name", "alice read key", "subject", "alice",
                "scopes", List.of("mcp:read")), null, "application/json", null);
        String readKey = parse(key).path("key").asText();
        Resp response = call(external, "POST", "/mcp",
                Map.of("jsonrpc", "2.0", "id", 20, "method", "tools/call",
                        "params", Map.of("name", "run_select",
                                "arguments", Map.of("serviceId", "pg", "db", "demo",
                                        "sql", "SELECT order_id, region, amount FROM demo.orders"))),
                readKey, "application/json", "application/json, text/event-stream");
        JsonNode result = parse(response).at("/result");
        assertTrue(result.path("isError").asBoolean());
        assertEquals("INSUFFICIENT_SCOPE", result.at("/structuredContent/error").asText());
    }

    @Test
    @Order(4)
    void dataQueryFlowNodeInheritsSubjectGrantsAndRejectsConsole() throws Exception {
        Resp created = call(admin, "POST", "/api/action/flows",
                Map.of("name", "data lookup action", "template", "blank", "mcpEnabled", true,
                        "riskTier", "safe_write"), null, "application/json", null);
        assertEquals(200, created.status(), created.body());
        String flowId = parse(created).path("id").asText();
        var dsl = json.readTree("""
                {
                  "version":"1.0","name":"data lookup action","description":"受控查数动作",
                  "exposure":{"mcp":{"enabled":true,"toolName":"lookup_orders_action","description":"受控查询订单",
                    "riskTier":"safe_write","dryRunSupported":true,"idempotencyKeyExpr":"input.requestId","auth":"bearer"}},
                  "nodes":[
                    {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口",
                     "config":{"toolName":"lookup_orders_action","inputSchema":{"type":"object","required":["requestId"],
                       "properties":{"requestId":{"type":"string"}}}}},
                    {"id":"query","category":"connector","kind":"data_query","label":"受控数据查询",
                     "config":{"serviceId":"pg","db":"demo","sql":"SELECT order_id, region, amount FROM demo.orders"}},
                    {"id":"out","category":"transform","kind":"mapping","label":"输出",
                     "config":{"mappings":{"topOrder":"{{steps.query.output.rows.0.order_id}}","amount":"{{steps.query.output.rows.0.amount}}"}}}
                  ],
                  "edges":[{"source":"entry","target":"query"},{"source":"query","target":"out"}]
                }
                """);
        Resp put = call(admin, "PUT", "/api/action/flows/" + flowId,
                Map.of("dsl", dsl, "status", "PUBLISHED"), null, "application/json", null);
        assertEquals(200, put.status(), put.body());

        Resp grant = call(admin, "PUT", "/api/subjects/alice",
                Map.of("flows", List.of(Map.of("flowId", flowId, "preview", true, "execute", true)), "templates", List.of()),
                null, "application/json", null);
        assertEquals(200, grant.status(), grant.body());
        Resp key = call(admin, "POST", "/api/keys", Map.of("name", "alice action key", "subject", "alice",
                "scopes", List.of("mcp:read", "mcp:sql", "mcp:write")), null, "application/json", null);
        String actionKey = parse(key).path("key").asText();

        JsonNode result = tool(actionKey, "execute_action", Map.of(
                "action", "lookup_orders_action",
                "input", Map.of("requestId", "req-lookup-1"),
                "idempotencyKey", "lookup-op-1"));
        assertEquals("SUCCESS", result.path("status").asText(), result.toString());
        String executionId = result.path("executionId").asText();
        JsonNode execution = parse(call(admin, "GET", "/api/action/executions/" + executionId, null, null, null, null));
        assertEquals("ORD-1", execution.path("output").path("topOrder").asText(), execution.toString());
        assertEquals(12.5, execution.path("output").path("amount").asDouble(), 0.0001);
        assertEquals(1, execution.at("/steps/1/output/rows").size());

        Resp console = call(admin, "POST", "/api/action/flows/" + flowId + "/run",
                Map.of("dryRun", false, "input", Map.of("requestId", "req-console"),
                        "idempotencyKey", "console-lookup-1"), null, "application/json", null);
        assertEquals(200, console.status(), console.body());
        assertEquals("FAILED", parse(console).path("status").asText());
        assertTrue(parse(console).path("error").asText().contains("业务主体密钥"));
    }
}
