package cc.provid.mcp;

import cc.provid.mcp.action.infra.ConnectionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.InputStream;
import java.net.CookieManager;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class NodeFeatureIntegrationTest {
    @LocalServerPort int port;
    private static Path dbFile;

    static {
        try {
            dbFile = Files.createTempFile("provid-mcp-node-test-", ".db");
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

    @Autowired ConnectionRepository connectionRepository;
    private String childFlowId;

    private record Resp(int status, String body) {}

    @BeforeAll
    void login() throws Exception {
        Resp login = call(admin, "POST", "/api/auth/login",
                Map.of("username", "admin", "password", "test-admin-password-123"), null, "application/json");
        assertEquals(200, login.status(), login.body());
    }

    private Resp call(HttpClient client, String method, String path, Object body, String bearer, String contentType) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(25));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (contentType != null) b.header("Content-Type", contentType);
        if (body != null) {
            b.method(method, HttpRequest.BodyPublishers.ofString(
                    body instanceof String s ? s : json.writeValueAsString(body), StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = client.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Resp(resp.statusCode(), resp.body());
    }

    private JsonNode parse(Resp r) throws Exception {
        return json.readTree(r.body());
    }

    private String createFlow(String name) throws Exception {
        Resp created = call(admin, "POST", "/api/action/flows",
                Map.of("name", name, "template", "blank", "mcpEnabled", false), null, "application/json");
        assertEquals(200, created.status(), created.body());
        return parse(created).path("id").asText();
    }

    private Resp publishFlow(String id, ObjectNode dsl) throws Exception {
        dsl.put("version", "1.0");
        return call(admin, "PUT", "/api/action/flows/" + id,
                Map.of("dsl", dsl, "status", "PUBLISHED"), null, "application/json");
    }

    private Resp runFlow(String id, boolean dryRun, Map<String, Object> input) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dryRun", dryRun);
        body.put("input", input);
        if (!dryRun) body.put("idempotencyKey", "test-op-" + java.util.UUID.randomUUID());
        return call(admin, "POST", "/api/action/flows/" + id + "/run",
                body, null, "application/json");
    }

    private static ObjectNode node(ObjectMapper json, String id, String category, String kind, String label,
                                   Map<String, Object> config) {
        ObjectNode n = json.createObjectNode();
        n.put("id", id);
        n.put("category", category);
        n.put("kind", kind);
        n.put("label", label);
        n.set("config", json.valueToTree(config));
        return n;
    }

    private static ObjectNode flow(ObjectMapper json, String name, List<ObjectNode> nodes, List<String[]> edges) {
        ObjectNode dsl = json.createObjectNode();
        dsl.put("name", name);
        dsl.put("description", name);
        ArrayNode ns = json.createArrayNode();
        nodes.forEach(ns::add);
        dsl.set("nodes", ns);
        ArrayNode es = json.createArrayNode();
        for (String[] e : edges) {
            ObjectNode edge = json.createObjectNode();
            edge.put("source", e[0]);
            edge.put("target", e[1]);
            if (e.length > 2 && e[2] != null) edge.put("label", e[2]);
            es.add(edge);
        }
        dsl.set("edges", es);
        return dsl;
    }

    @Test
    @Order(1)
    void nodeCatalogAndPublishGuards() throws Exception {
        Resp catalog = call(admin, "GET", "/api/action/node-catalog", null, null, null);
        assertEquals(200, catalog.status(), catalog.body());
        JsonNode nodes = parse(catalog).path("nodes");
        assertTrue(nodes.size() >= 48, "节点库数量: " + nodes.size());
        Map<String, JsonNode> byKind = new LinkedHashMap<>();
        for (JsonNode n : nodes) byKind.put(n.path("kind").asText(), n);
        assertTrue(byKind.get("mock_response").path("debugOnly").asBoolean());
        assertTrue(byKind.get("mock_response").path("available").asBoolean());
        assertTrue(byKind.get("dubbo").path("requiresPlugin").asBoolean());
        assertFalse(byKind.get("dubbo").path("available").asBoolean());
        assertTrue(byKind.get("sftp_read").path("available").asBoolean());
        assertTrue(byKind.get("kafka_send").path("available").asBoolean());

        String debugId = createFlow("debug publish guard");
        ObjectNode debugDsl = flow(json, "debug publish guard", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of("inputSchema", Map.of("type", "object", "properties", Map.of()))),
                node(json, "mock", "transform", "mock_response", "模拟", Map.of("response", Map.of("ok", true)))
        ), List.<String[]>of(new String[]{"entry", "mock"}));
        Resp debugPublish = publishFlow(debugId, debugDsl);
        assertEquals(422, debugPublish.status(), debugPublish.body());
        assertEquals("DEBUG_NODE_NOT_PUBLISHABLE", parse(debugPublish).path("error").asText());

        Resp conn = call(admin, "POST", "/api/action/connections",
                Map.of("name", "dubbo test", "kind", "dubbo", "endpoint", "dubbo://127.0.0.1:20880"),
                null, "application/json");
        assertEquals(200, conn.status(), conn.body());
        String connId = parse(conn).path("id").asText();
        String dubboId = createFlow("dubbo plugin guard");
        ObjectNode dubboDsl = flow(json, "dubbo plugin guard", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of("inputSchema", Map.of("type", "object", "properties", Map.of()))),
                node(json, "rpc", "connector", "dubbo", "Dubbo", Map.of("connectionId", connId, "interfaceName", "com.demo.Service", "method", "ping"))
        ), List.<String[]>of(new String[]{"entry", "rpc"}));
        Resp dubboPublish = publishFlow(dubboId, dubboDsl);
        assertEquals(422, dubboPublish.status(), dubboPublish.body());
        assertEquals("CONNECTOR_PLUGIN_REQUIRED", parse(dubboPublish).path("error").asText());

        String rejectedId = createFlow("rejected node");
        ObjectNode rejectedDsl = flow(json, "rejected node", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of("inputSchema", Map.of("type", "object", "properties", Map.of()))),
                node(json, "bad", "transform", "javaCodeNode", "Java 脚本", Map.of())
        ), List.<String[]>of(new String[]{"entry", "bad"}));
        Resp rejected = publishFlow(rejectedId, rejectedDsl);
        assertEquals(422, rejected.status(), rejected.body());
        assertEquals("CONNECTOR_NOT_IMPLEMENTED", parse(rejected).path("error").asText());
    }

    @Test
    @Order(2)
    void asyncCallbackIsDurableOneTimeAndResumesExecution() throws Exception {
        String flowId = createFlow("async callback flow");
        ObjectNode dsl = flow(json, "async callback flow", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of(
                        "inputSchema", Map.of("type", "object", "properties", Map.of("orderId", Map.of("type", "string")),
                                "required", List.of("orderId")))),
                node(json, "wait", "control", "async_callback", "等待回调", Map.of("timeoutSec", 120)),
                node(json, "out", "transform", "mapping", "输出", Map.of("mappings", Map.of(
                        "value", "{{steps.wait.output.value}}", "order", "{{input.orderId}}")))
        ), List.<String[]>of(new String[]{"entry", "wait"}, new String[]{"wait", "out"}));
        Resp published = publishFlow(flowId, dsl);
        assertEquals(200, published.status(), published.body());

        Resp started = runFlow(flowId, false, Map.of("orderId", "ORD-9"));
        assertEquals(200, started.status(), started.body());
        JsonNode waitView = parse(started);
        assertEquals("WAITING_CALLBACK", waitView.path("status").asText(), waitView.toString());
        assertTrue(waitView.path("waitingCallback").asBoolean());
        String token = waitView.path("callbackToken").asText();
        assertTrue(token.startsWith("cb_"));
        String executionId = waitView.path("executionId").asText();

        Resp callback = call(external, "POST", "/api/action/callbacks/" + token,
                Map.of("value", "DONE"), null, "application/json");
        assertEquals(200, callback.status(), callback.body());
        JsonNode receipt = parse(callback);
        assertTrue(receipt.path("ok").asBoolean());
        assertEquals("SUCCESS", receipt.path("status").asText());

        JsonNode execution = parse(call(admin, "GET", "/api/action/executions/" + executionId, null, null, null));
        assertEquals("SUCCESS", execution.path("status").asText());
        assertEquals("DONE", execution.path("output").path("value").asText());
        assertEquals("ORD-9", execution.path("output").path("order").asText());

        Resp reused = call(external, "POST", "/api/action/callbacks/" + token,
                Map.of("value", "AGAIN"), null, "application/json");
        assertEquals(409, reused.status());
        assertEquals("CALLBACK_USED", parse(reused).path("error").asText());
        Resp fake = call(external, "POST", "/api/action/callbacks/cb_not-real",
                Map.of("value", "x"), null, "application/json");
        assertEquals(404, fake.status());
        assertEquals("CALLBACK_NOT_FOUND", parse(fake).path("error").asText());

        Resp waits = call(admin, "GET", "/api/action/async-waits", null, null, null);
        assertEquals(200, waits.status());
        assertTrue(waits.body().contains(executionId));
        assertFalse(waits.body().contains(token));
    }

    @Test
    @Order(3)
    void subProcessVersionPinAndGuards() throws Exception {
        childFlowId = createFlow("child mapping flow");
        ObjectNode childDsl = flow(json, "child mapping flow", List.of(
                node(json, "entry", "trigger", "mcp_action", "子流程入口", Map.of()),
                node(json, "map", "transform", "mapping", "映射", Map.of("mappings", Map.of(
                        "childValue", "{{input.value}}", "label", "child-{{input.value}}")))
        ), List.<String[]>of(new String[]{"entry", "map"}));
        Resp childPub = publishFlow(childFlowId, childDsl);
        assertEquals(200, childPub.status(), childPub.body());

        String successId = createFlow("parent success");
        ObjectNode successDsl = flow(json, "parent success", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of(
                        "inputSchema", Map.of("type", "object", "properties", Map.of("value", Map.of("type", "string"))))),
                node(json, "sub", "control", "sub_process", "子流程", Map.of("flowId", childFlowId)),
                node(json, "out", "transform", "mapping", "最终输出", Map.of("mappings", Map.of(
                        "final", "{{steps.sub.output.result.childValue}}")))
        ), List.<String[]>of(new String[]{"entry", "sub"}, new String[]{"sub", "out"}));
        Resp successPub = publishFlow(successId, successDsl);
        assertEquals(200, successPub.status(), successPub.body());
        Resp run = runFlow(successId, false, Map.of("value", "abc"));
        assertEquals(200, run.status(), run.body());
        JsonNode runJson = parse(run);
        assertEquals("SUCCESS", runJson.path("status").asText(), runJson.toString());
        assertEquals("abc", runJson.path("output").path("final").asText());

        String cycleId = createFlow("self subflow");
        ObjectNode cycleDsl = flow(json, "self subflow", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of()),
                node(json, "sub", "control", "sub_process", "自调用", Map.of("flowId", cycleId))
        ), List.<String[]>of(new String[]{"entry", "sub"}));
        Resp cycle = publishFlow(cycleId, cycleDsl);
        assertEquals(422, cycle.status(), cycle.body());
        assertEquals("SUBFLOW_CYCLE", parse(cycle).path("error").asText());

        String approvalChildId = createFlow("child with approval");
        ObjectNode approvalChild = flow(json, "child with approval", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of()),
                node(json, "approve", "control", "approval", "审批", Map.of("message", "确认")),
                node(json, "out", "transform", "mapping", "映射", Map.of("mappings", Map.of("ok", "yes")))
        ), List.<String[]>of(new String[]{"entry", "approve"}, new String[]{"approve", "out", "已批准"}));
        assertEquals(200, publishFlow(approvalChildId, approvalChild).status());
        String badParentId = createFlow("parent with approval child");
        ObjectNode badParent = flow(json, "parent with approval child", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of()),
                node(json, "sub", "control", "sub_process", "审批子流程", Map.of("flowId", approvalChildId))
        ), List.<String[]>of(new String[]{"entry", "sub"}));
        Resp badParentPub = publishFlow(badParentId, badParent);
        assertEquals(422, badParentPub.status(), badParentPub.body());
        assertEquals("SUBPROCESS_UNSUPPORTED", parse(badParentPub).path("error").asText());

        // Parent plan binds the child publication revision; republishing child invalidates pending approval.
        String parentId = createFlow("parent version pin");
        ObjectNode parentDsl = flow(json, "parent version pin", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of(
                        "inputSchema", Map.of("type", "object", "properties", Map.of("value", Map.of("type", "string"))))),
                node(json, "approve", "control", "approval", "父审批", Map.of("message", "确认子流程")),
                node(json, "sub", "control", "sub_process", "子流程", Map.of("flowId", childFlowId)),
                node(json, "out", "transform", "mapping", "输出", Map.of("mappings", Map.of(
                        "final", "{{steps.sub.output.result.childValue}}")))
        ), List.<String[]>of(new String[]{"entry", "approve"}, new String[]{"approve", "sub", "已批准"}, new String[]{"sub", "out"}));
        Resp parentPub = publishFlow(parentId, parentDsl);
        assertEquals(200, parentPub.status(), parentPub.body());
        Resp parentRun = runFlow(parentId, false, Map.of("value", "first"));
        assertEquals(200, parentRun.status(), parentRun.body());
        JsonNode waitApproval = parse(parentRun);
        assertEquals("WAITING_APPROVAL", waitApproval.path("status").asText());
        String approvalId = waitApproval.path("approvalId").asText();

        ObjectNode changedChild = flow(json, "child mapping flow", List.of(
                node(json, "entry", "trigger", "mcp_action", "子流程入口", Map.of()),
                node(json, "map", "transform", "mapping", "映射", Map.of("mappings", Map.of(
                        "childValue", "v2-{{input.value}}")))
        ), List.<String[]>of(new String[]{"entry", "map"}));
        assertEquals(200, publishFlow(childFlowId, changedChild).status());
        Resp approved = call(admin, "POST", "/api/action/approvals/" + approvalId + "/resolve",
                Map.of("action", "approved"), null, "application/json");
        assertEquals(409, approved.status(), approved.body());
        assertEquals("PLAN_CHANGED", parse(approved).path("error").asText());
    }

    @Test
    @Order(4)
    void tcpAndHttpFileTransferNodes() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    byte[] buf = new byte[32];
                    int n = socket.getInputStream().read(buf);
                    assertEquals("ping", new String(buf, 0, Math.max(0, n), StandardCharsets.UTF_8));
                    socket.getOutputStream().write("pong".getBytes(StandardCharsets.UTF_8));
                    socket.getOutputStream().flush();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            t.start();
            Resp conn = call(admin, "POST", "/api/action/connections",
                    Map.of("name", "tcp echo", "kind", "tcp", "endpoint", "tcp://127.0.0.1:" + server.getLocalPort()),
                    null, "application/json");
            assertEquals(200, conn.status(), conn.body());
            String connId = parse(conn).path("id").asText();
            String flowId = createFlow("tcp flow");
            ObjectNode dsl = flow(json, "tcp flow", List.of(
                    node(json, "entry", "trigger", "mcp_action", "入口", Map.of()),
                    node(json, "tcp", "connector", "tcp", "TCP", Map.of("connectionId", connId,
                            "payload", "ping", "expectResponse", true, "timeoutMs", 2000))
            ), List.<String[]>of(new String[]{"entry", "tcp"}));
            assertEquals(200, publishFlow(flowId, dsl).status());
            Resp run = runFlow(flowId, false, Map.of());
            assertEquals(200, run.status(), run.body());
            JsonNode result = parse(run);
            assertEquals("SUCCESS", result.path("status").asText(), result.toString());
            assertEquals("pong", result.path("output").path("response").asText());
            t.join(3000);
        }

        AtomicReference<byte[]> uploaded = new AtomicReference<>();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/upload", exchange -> {
            uploaded.set(exchange.getRequestBody().readAllBytes());
            byte[] response = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        http.createContext("/download", exchange -> {
            byte[] response = "hello-file".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        http.start();
        try {
            String base = "http://127.0.0.1:" + http.getAddress().getPort();
            String flowId = createFlow("file transfer flow");
            ObjectNode dsl = flow(json, "file transfer flow", List.of(
                    node(json, "entry", "trigger", "mcp_action", "入口", Map.of()),
                    node(json, "upload", "connector", "file_upload", "上传", Map.of(
                            "url", base + "/upload", "method", "PUT", "content", "abc",
                            "contentType", "text/plain")),
                    node(json, "download", "connector", "file_download", "下载", Map.of(
                            "url", base + "/download", "maxBytes", 100))
            ), List.<String[]>of(new String[]{"entry", "upload"}, new String[]{"upload", "download"}));
            Resp pub = publishFlow(flowId, dsl);
            assertEquals(200, pub.status(), pub.body());
            Resp run = runFlow(flowId, false, Map.of());
            assertEquals(200, run.status(), run.body());
            JsonNode result = parse(run);
            assertEquals("SUCCESS", result.path("status").asText(), result.toString());
            assertEquals("abc", new String(uploaded.get(), StandardCharsets.UTF_8));
            assertEquals("hello-file", new String(Base64.getDecoder().decode(
                    result.path("output").path("contentBase64").asText()), StandardCharsets.UTF_8));
            assertEquals(10, result.path("output").path("size").asInt());
        } finally {
            http.stop(0);
        }
    }

    @Test
    @Order(5)
    void jdbcWriteAndSqlExecuteAgainstSqliteFixture() throws Exception {
        Path sqlite = Files.createTempFile("provid-mcp-jdbc-", ".db");
        Files.deleteIfExists(sqlite);
        String url = "jdbc:sqlite:" + sqlite.toAbsolutePath();
        try (Connection c = DriverManager.getConnection(url); var st = c.createStatement()) {
            st.execute("CREATE TABLE tickets (id INTEGER PRIMARY KEY, title TEXT NOT NULL, amount REAL)");
        }
        connectionRepository.createWithId("sqlite_ticket_db", "SQLite fixture", "postgres", url,
                Map.of(), "test fixture", "UNVERIFIED");

        String flowId = createFlow("jdbc write flow");
        Map<String, Object> insertConfig = new LinkedHashMap<>();
        insertConfig.put("connectionId", "sqlite_ticket_db");
        insertConfig.put("table", "tickets");
        insertConfig.put("columns", Map.of("id", "{{input.id}}", "title", "{{input.title}}", "amount", "{{input.amount}}"));
        insertConfig.put("expectedRows", 1);
        Map<String, Object> updateConfig = new LinkedHashMap<>();
        updateConfig.put("connectionId", "sqlite_ticket_db");
        updateConfig.put("sql", "UPDATE tickets SET title = {{input.title}} WHERE id = {{input.id}}");
        updateConfig.put("expectedRows", 1);
        Map<String, Object> batchConfig = new LinkedHashMap<>();
        batchConfig.put("connectionId", "sqlite_ticket_db");
        batchConfig.put("table", "tickets");
        batchConfig.put("rows", List.of(
                Map.of("id", 11, "title", "batch-a", "amount", 1),
                Map.of("id", 12, "title", "batch-b", "amount", 2)));
        batchConfig.put("expectedRows", 1);
        ObjectNode dsl = flow(json, "jdbc write flow", List.of(
                node(json, "entry", "trigger", "mcp_action", "入口", Map.of(
                        "inputSchema", Map.of("type", "object", "properties", Map.of(
                                "id", Map.of("type", "number"), "title", Map.of("type", "string"),
                                "amount", Map.of("type", "number"))))),
                node(json, "insert", "connector", "jdbc_write", "插入", insertConfig),
                node(json, "update", "connector", "sql_execute", "更新", updateConfig),
                node(json, "batch", "connector", "jdbc_write", "批量插入", batchConfig)
        ), List.<String[]>of(new String[]{"entry", "insert"}, new String[]{"insert", "update"}, new String[]{"update", "batch"}));
        Resp pub = publishFlow(flowId, dsl);
        assertEquals(200, pub.status(), pub.body());
        Resp run = runFlow(flowId, false, Map.of("id", 10, "title", "O'Brien", "amount", 12.5));
        assertEquals(200, run.status(), run.body());
        JsonNode result = parse(run);
        assertEquals("SUCCESS", result.path("status").asText(), result.toString());
        assertEquals(2, result.path("output").path("rows").asInt());

        try (Connection c = DriverManager.getConnection(url);
             PreparedStatement ps = c.prepareStatement("SELECT title, amount FROM tickets WHERE id=10")) {
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("O'Brien", rs.getString(1));
                assertEquals(12.5, rs.getDouble(2), 0.0001);
            }
        }
        try (Connection c = DriverManager.getConnection(url);
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM tickets");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals(3, rs.getInt(1));
        }
        Files.deleteIfExists(sqlite);
    }
}
