package cc.provid.mcp;

import cc.provid.mcp.action.core.FlowPolicy;
import cc.provid.mcp.action.core.NodeCatalog;
import cc.provid.mcp.action.infra.FlowEngine;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NodeEngineTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowEngine engine = new FlowEngine(null, json);

    private JsonNode dsl(String text) throws Exception {
        return json.readTree(text);
    }

    private Map<String, Object> input() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("amount", 149.6);
        input.put("tag", "VIP");
        input.put("name", "  Alice  ");
        input.put("code", "A1");
        input.put("status", "NEW");
        input.put("items", List.of(
                Map.of("name", "one", "amount", 150),
                Map.of("name", "two", "amount", 80),
                Map.of("name", "three", "amount", 220)));
        input.put("extraItems", List.of(Map.of("name", "four", "amount", 300)));
        return input;
    }

    @Test
    void transformAndVariableNodesCovered() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","name":"transform coverage",
                  "nodes":[
                    {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{"inputSchema":{"type":"object","properties":{"amount":{"type":"number"},"tag":{"type":"string"},"name":{"type":"string"},"code":{"type":"string"},"status":{"type":"string"},"items":{"type":"array"},"extraItems":{"type":"array"}},"required":["amount"]}}},
                    {"id":"vars","category":"transform","kind":"variable_set","label":"执行变量","config":{"variables":{"total":{"op":"increment","value":"{{input.amount}}"},"tag":"{{input.tag}}"}}},
                    {"id":"clean","category":"transform","kind":"data_transform","label":"清洗","config":{"source":"input","operations":[{"op":"trim","field":"name"},{"op":"round","field":"amount","scale":0}]}},
                    {"id":"valuemap","category":"transform","kind":"field_value_map","label":"枚举映射","config":{"source":"input","mappings":{"status":{"NEW":"新建","OLD":"历史"}}}},
                    {"id":"filter","category":"transform","kind":"data_filter","label":"过滤","config":{"source":"input.items","condition":"item.amount >= 100","maxItems":10}},
                    {"id":"merge","category":"transform","kind":"data_merge","label":"合并","config":{"sources":["input.items","input.extraItems"],"mode":"array","maxItems":3}},
                    {"id":"split","category":"transform","kind":"data_split","label":"拆分","config":{"source":"input.items","chunkSize":2,"maxItems":10}},
                    {"id":"tpl","category":"transform","kind":"template_render","label":"模板","config":{"template":"{{vars.tag}}|{{vars.total}}|{{steps.clean.output.data.name}}"}},
                    {"id":"crop","category":"transform","kind":"response_crop","label":"裁剪","config":{"source":"steps.clean.output.data","include":["name","code","amount"],"exclude":["code"]}},
                    {"id":"ret","category":"transform","kind":"return_data","label":"返回","config":{"fields":{"summary":"{{steps.tpl.output.text}}","count":"{{steps.filter.output.count}}","cropped":"{{steps.crop.output}}","merged":"{{steps.merge.output.count}}","chunks":"{{steps.split.output.count}}","status":"{{steps.valuemap.output.data.status}}"}}}
                  ],
                  "edges":[
                    {"source":"entry","target":"vars"},{"source":"vars","target":"clean"},{"source":"clean","target":"valuemap"},
                    {"source":"valuemap","target":"filter"},{"source":"filter","target":"merge"},{"source":"merge","target":"split"},
                    {"source":"split","target":"tpl"},{"source":"tpl","target":"crop"},{"source":"crop","target":"ret"}
                  ]
                }
                """);
        FlowEngine.RunResult result = engine.run(dsl, input(), true, "safe_write");
        assertEquals("SUCCESS", result.status(), result.error());
        Map<?, ?> steps = stepsById(result);
        Map<?, ?> vars = (Map<?, ?>) ((Map<?, ?>) steps.get("vars")).get("output");
        assertEquals("VIP", ((Map<?, ?>) vars.get("variables")).get("tag"));
        assertEquals(0, new BigDecimal("149.6").compareTo(new BigDecimal(
                String.valueOf(((Map<?, ?>) vars.get("variables")).get("total")))));
        Map<?, ?> clean = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) steps.get("clean")).get("output")).get("data");
        assertEquals("Alice", clean.get("name"));
        assertEquals(0, new BigDecimal("150").compareTo(new BigDecimal(String.valueOf(clean.get("amount")))));
        Map<?, ?> mapped = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) steps.get("valuemap")).get("output")).get("data");
        assertEquals("新建", mapped.get("status"));
        assertEquals(2, ((Map<?, ?>) ((Map<?, ?>) steps.get("filter")).get("output")).get("count"));
        Map<?, ?> merged = (Map<?, ?>) ((Map<?, ?>) steps.get("merge")).get("output");
        assertEquals(3, merged.get("count"));
        assertEquals(true, merged.get("truncated"));
        Map<?, ?> split = (Map<?, ?>) ((Map<?, ?>) steps.get("split")).get("output");
        assertEquals(2, split.get("count"));
        assertEquals("VIP|149.6|Alice", ((Map<?, ?>) ((Map<?, ?>) steps.get("tpl")).get("output")).get("text"));
        Map<?, ?> cropped = (Map<?, ?>) ((Map<?, ?>) steps.get("crop")).get("output");
        assertEquals("Alice", cropped.get("name"));
        assertFalse(cropped.containsKey("code"));
        Map<?, ?> output = (Map<?, ?>) result.output();
        assertEquals("VIP|149.6|Alice", output.get("summary"));
        assertEquals(2, ((Number) output.get("count")).intValue());
        assertEquals(3, ((Number) output.get("merged")).intValue());
        assertEquals(2, ((Number) output.get("chunks")).intValue());
        assertEquals("新建", output.get("status"));
        assertEquals("Alice", ((Map<?, ?>) output.get("cropped")).get("name"));
    }

    @Test
    void debugAndMockNodesRunInDraftButAreNotPublishable() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","name":"debug draft",
                  "nodes":[
                    {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                    {"id":"mock","category":"transform","kind":"mock_response","label":"模拟响应","config":{"response":{"ok":true,"value":"{{input.x}}"}}},
                    {"id":"log","category":"transform","kind":"debug_log","label":"调试输出","config":{"label":"check","value":"{{steps.mock.output.mock.value}}"}},
                    {"id":"note","category":"transform","kind":"note","label":"说明","config":{"text":"草稿说明"}}
                  ],
                  "edges":[{"source":"entry","target":"mock"},{"source":"mock","target":"log"},{"source":"log","target":"note"}]
                }
                """);
        FlowEngine.RunResult result = engine.run(dsl, Map.of("x", 7), true, "safe_write");
        assertEquals("SUCCESS", result.status());
        Map<?, ?> steps = stepsById(result);
        assertEquals("草稿说明", ((Map<?, ?>) ((Map<?, ?>) steps.get("note")).get("output")).get("note"));
        assertEquals(7, ((Map<?, ?>) ((Map<?, ?>) steps.get("log")).get("output")).get("value"));
    }

    @Test
    void delayNodeIsBoundedAndDryRunSkipsSleeping() throws Exception {
        JsonNode dsl = dsl("""
                {"version":"1.0","name":"delay",
                 "nodes":[
                   {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                   {"id":"wait","category":"control","kind":"delay","label":"等待","config":{"milliseconds":5}}
                 ],
                 "edges":[{"source":"entry","target":"wait"}]}
                """);
        long start = System.nanoTime();
        FlowEngine.RunResult dry = engine.run(dsl, Map.of(), true, "safe_write");
        assertEquals("SUCCESS", dry.status());
        long dryElapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(dryElapsedMs < 500, "dry-run 不应实际睡眠: " + dryElapsedMs);
        FlowEngine.RunResult run = engine.run(dsl, Map.of(), false, "safe_write");
        assertEquals("SUCCESS", run.status(), run.error());
        Map<?, ?> waitStep = (Map<?, ?>) stepsById(run).get("wait");
        Map<?, ?> waitOut = (Map<?, ?>) waitStep.get("output");
        assertEquals(5, ((Number) waitOut.get("waitedMs")).intValue());

        String badDelay = """
                {"version":"1.0","name":"bad delay","nodes":[
                  {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                  {"id":"wait","category":"control","kind":"delay","label":"等待","config":{"milliseconds":60000}}
                ],"edges":[{"source":"entry","target":"wait"}]}
                """;
        assertEquals("BAD_DELAY", assertThrows(Problem.class,
                () -> FlowPolicy.validate(dsl(badDelay), "safe_write")).code());
    }

    @Test
    void approvalResumeRestoresExecutionScopedVariables() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","name":"variable resume",
                  "nodes":[
                    {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{"inputSchema":{"type":"object","properties":{"value":{"type":"number"}}}}},
                    {"id":"vars","category":"transform","kind":"variable_set","label":"变量","config":{"variables":{"total":"{{input.value}}"}}},
                    {"id":"approve","category":"control","kind":"approval","label":"审批","config":{"message":"确认金额 {{vars.total}}"}},
                    {"id":"ret","category":"transform","kind":"return_data","label":"返回","config":{"fields":{"total":"{{vars.total}}","decision":"{{steps.approve.output.decision}}"}}}
                  ],
                  "edges":[{"source":"entry","target":"vars"},{"source":"vars","target":"approve"},{"source":"approve","target":"ret","label":"已批准"}]
                }
                """);
        FlowEngine.RunResult paused = engine.run(dsl, Map.of("value", 88), false, "guarded_write");
        assertEquals("WAITING_APPROVAL", paused.status());
        assertEquals("确认金额 88", paused.pending().summary());
        FlowEngine.RunResult resumed = engine.resume(dsl, Map.of("value", 88), paused.steps(),
                "approve", Map.of("decision", "approved", "approvedBy", "admin"), false, "guarded_write");
        assertEquals("SUCCESS", resumed.status(), resumed.error());
        Map<?, ?> output = (Map<?, ?>) resumed.output();
        assertEquals("88", String.valueOf(output.get("total")));
        assertEquals("approved", output.get("decision"));
    }

    @Test
    void policyAndCatalogRefuseRejectedDangerousNodes() throws Exception {
        for (String rejected : List.of("gateWay", "sharedVariableNode", "javaCodeNode", "javaBeanNode",
                "eventNode", "pythonNode", "javaScriptCodeNode", "shellNode", "ExecNode", "htmlPageNode")) {
            assertTrue(NodeCatalog.find(rejected).isEmpty(), "应拒绝节点: " + rejected);
        }
        List<String> covered = List.of("mcp_action", "webhook", "schedule", "http", "soap", "im_bot",
                "email_send", "postgres", "mysql", "doris", "jdbc_write", "sql_execute", "data_query",
                "tcp", "sftp_read", "sftp_write", "ftp_read", "ftp_write", "file_download", "file_upload",
                "kafka_send", "rabbitmq_send", "rocketmq_send", "mqtt_send", "jms_send", "dubbo",
                "mapping", "field_value_map", "data_filter", "data_transform", "template_render",
                "response_crop", "return_data", "data_merge", "data_split", "variable_set", "schema_validate",
                "xml_json", "script", "note", "mock_response", "debug_log", "switch", "approval",
                "async_queue", "async_callback", "delay", "sub_process", "compensate");
        for (String kind : covered) assertTrue(NodeCatalog.find(kind).isPresent(), "缺少节点: " + kind);

        String select = """
                {"version":"1.0","name":"bad sql","nodes":[
                  {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                  {"id":"write","category":"connector","kind":"postgres","label":"写","config":{"connectionId":"pg","sql":"SELECT * FROM demo.orders"}}
                ],"edges":[{"source":"entry","target":"write"}]}
                """;
        assertEquals("READ_SQL_FORBIDDEN", assertThrows(Problem.class,
                () -> FlowPolicy.validate(dsl(select), "safe_write")).code());

        String templateQuery = """
                {"version":"1.0","name":"bad query","nodes":[
                  {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                  {"id":"query","category":"connector","kind":"data_query","label":"查询","config":{"serviceId":"pg","db":"demo","sql":"SELECT * FROM demo.orders WHERE id = {{input.id}}"}}
                ],"edges":[{"source":"entry","target":"query"}]}
                """;
        assertEquals("INVALID_QUERY", assertThrows(Problem.class,
                () -> FlowPolicy.validate(dsl(templateQuery), "safe_write")).code());

        String goodQuery = """
                {"version":"1.0","name":"good query","nodes":[
                  {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                  {"id":"query","category":"connector","kind":"data_query","label":"查询","config":{"serviceId":"pg","db":"demo","sql":"SELECT order_id, region, amount FROM demo.orders"}}
                ],"edges":[{"source":"entry","target":"query"}]}
                """;
        assertDoesNotThrow(() -> FlowPolicy.validate(dsl(goodQuery), "safe_write"));

        String badTable = """
                {"version":"1.0","name":"bad table","nodes":[
                  {"id":"entry","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                  {"id":"write","category":"connector","kind":"jdbc_write","label":"写","config":{"connectionId":"pg","table":"orders;drop","columns":{"amount":1}}}
                ],"edges":[{"source":"entry","target":"write"}]}
                """;
        assertEquals("INVALID_TABLE", assertThrows(Problem.class,
                () -> FlowPolicy.validate(dsl(badTable), "safe_write")).code());

        String badWait = """
                {"version":"1.0","name":"bad wait","nodes":[
                  {"id":"entry","category":"trigger","kind":"schedule","label":"定时","config":{}},
                  {"id":"wait","category":"control","kind":"async_callback","label":"回调","config":{"timeoutSec":5}}
                ],"edges":[{"source":"entry","target":"wait"}]}
                """;
        assertEquals("BAD_TIMEOUT", assertThrows(Problem.class,
                () -> FlowPolicy.validate(dsl(badWait), "safe_write")).code());
    }

    private static Map<?, ?> stepsById(FlowEngine.RunResult result) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (FlowEngine.Step s : result.steps()) map.put(s.nodeId(), Map.of("output", s.output()));
        return map;
    }
}
