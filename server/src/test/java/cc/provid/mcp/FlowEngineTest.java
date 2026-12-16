package cc.provid.mcp;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.action.core.FlowTemplates;
import cc.provid.mcp.action.infra.FlowEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FlowEngineTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowEngine engine = new FlowEngine(null, json);

    private JsonNode dsl(String text) throws Exception {
        return json.readTree(text);
    }

    @Test
    void actionTemplatePausesAtApprovalGate() throws Exception {
        JsonNode dsl = FlowTemplates.build(json, "action-write", "f1", "测试动作", "desc", true, "high_risk");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("requestId", "r1");
        input.put("targetId", "T-1");
        input.put("payload", "hello");

        FlowEngine.RunResult result = engine.run(dsl, input, true, "high_risk");
        assertEquals("WAITING_APPROVAL", result.status());
        assertNotNull(result.pending());
        assertTrue(result.pending().summary().contains("请人工确认") || result.pending().summary().length() > 0);
        assertEquals(2, result.steps().size());
        assertTrue(result.steps().stream().allMatch(s -> "success".equals(s.status())));
    }

    @Test
    void switchSelectsOnlyMatchingBranch() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","id":"f2","name":"switch test","tags":[],
                  "nodes":[
                    {"id":"start","category":"trigger","kind":"webhook","label":"入口","config":{}},
                    {"id":"gate","category":"control","kind":"switch","label":"分流","config":{"expression":"input.amount >= 100","trueLabel":"big","falseLabel":"small"}},
                    {"id":"big","category":"transform","kind":"mapping","label":"大额","config":{"mappings":{"size":"big","amount":"{{input.amount}}"}}},
                    {"id":"small","category":"transform","kind":"mapping","label":"小额","config":{"mappings":{"size":"small","amount":"{{input.amount}}"}}}
                  ],
                  "edges":[
                    {"id":"e1","source":"start","target":"gate"},
                    {"id":"e2","source":"gate","target":"big","label":"big"},
                    {"id":"e3","source":"gate","target":"small","label":"small"}
                  ]
                }
                """);
        FlowEngine.RunResult big = engine.run(dsl, Map.of("amount", 150), true, "guarded_write");
        assertEquals("SUCCESS", big.status());
        assertEquals(3, big.steps().size());
        assertTrue(big.steps().stream().anyMatch(s -> s.nodeId().equals("big")));
        assertFalse(big.steps().stream().anyMatch(s -> s.nodeId().equals("small")));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) big.output();
        assertEquals("big", out.get("size"));

        FlowEngine.RunResult small = engine.run(dsl, Map.of("amount", 20), true, "guarded_write");
        assertEquals("SUCCESS", small.status());
        assertTrue(small.steps().stream().anyMatch(s -> s.nodeId().equals("small")));
    }

    @Test
    void unsupportedConnectorCannotReportCompensated() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","id":"f3","name":"comp test","tags":[],
                  "nodes":[
                    {"id":"start","category":"trigger","kind":"webhook","label":"入口","config":{}},
                    {"id":"write","category":"connector","kind":"sftp","label":"写文件","config":{"note":"x"}},
                    {"id":"rollback","category":"control","kind":"compensate","label":"补偿","config":{"note":"记录失败"}}
                  ],
                  "edges":[
                    {"id":"e1","source":"start","target":"write"},
                    {"id":"e2","source":"write","target":"rollback","label":"异常"}
                  ]
                }
                """);
        assertEquals("CONNECTOR_NOT_IMPLEMENTED",assertThrows(cc.provid.mcp.platform.Problem.class,
                () -> engine.run(dsl,Map.of(),false,"guarded_write")).code());
    }

    @Test
    void resumeAfterApprovalCompletesRemainingNodes() throws Exception {
        JsonNode dsl = dsl("""
                {
                  "version":"1.0","id":"f4","name":"resume test","tags":[],
                  "nodes":[
                    {"id":"start","category":"trigger","kind":"mcp_action","label":"入口","config":{}},
                    {"id":"approve","category":"control","kind":"approval","label":"人工确认","config":{"message":"请确认 {{input.value}}"}},
                    {"id":"out","category":"transform","kind":"mapping","label":"输出","config":{"mappings":{"written":"{{input.value}}","ok":"yes"}}}
                  ],
                  "edges":[
                    {"id":"e1","source":"start","target":"approve"},
                    {"id":"e2","source":"approve","target":"out","label":"已批准"}
                  ]
                }
                """);
        FlowEngine.RunResult paused = engine.run(dsl, Map.of("value", 123), false, "high_risk");
        assertEquals("WAITING_APPROVAL", paused.status());
        assertEquals("approve", paused.pendingNodeId());

        FlowEngine.RunResult resumed = engine.resume(dsl, Map.of("value", 123), paused.steps(),
                "approve", Map.of("decision", "approved", "approvedBy", "admin"), false, "high_risk");
        assertEquals("SUCCESS", resumed.status());
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) resumed.output();
        assertEquals(123, out.get("written"));
        assertEquals("yes", out.get("ok"));
        assertEquals(3, resumed.steps().size());
    }
}
