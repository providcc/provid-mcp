package cc.provid.mcp.action.infra;


import cc.provid.mcp.action.application.FlowService;
import cc.provid.mcp.action.application.ImportService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** Load isolated samples only when explicitly enabled. */
@Component
public class BootstrapData implements ApplicationRunner {


    private final ConnectionRepository connections;
    private final FlowService flows;
    private final ImportService imports;
    private final boolean demo;
    private final ObjectMapper json;

    public BootstrapData(ConnectionRepository connections, FlowService flows,
                         ImportService imports, @org.springframework.beans.factory.annotation.Value("${provid-mcp.demo:false}") boolean demo, ObjectMapper json) {
        this.connections = connections;
        this.flows = flows;
        this.imports = imports;
        this.demo = demo;
        this.json = json;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        connections.list();
        if (!demo) return;
        JsonNode seed;
        try (var in = new ClassPathResource("seed.json").getInputStream()) {
            seed = json.readTree(in);
        }
        if (connections.list().isEmpty() && seed.path("connections").isArray()) {
            for (JsonNode c : seed.get("connections")) {
                Map<String, Object> cfg = new LinkedHashMap<>();
                if (c.hasNonNull("username")) cfg.put("username", c.get("username").asText());
                if (c.hasNonNull("password")) cfg.put("password", c.get("password").asText());
                String cid = c.hasNonNull("id") ? c.get("id").asText() : null;
                if (cid != null && !cid.isBlank()) {
                    connections.createWithId(cid, c.path("name").asText(), c.path("kind").asText(), c.path("endpoint").asText(),
                            cfg, c.path("description").asText(""), c.path("status").asText("UNVERIFIED"));
                } else {
                    connections.create(
                            c.path("name").asText(), c.path("kind").asText(), c.path("endpoint").asText(),
                            cfg, c.path("description").asText(""), c.path("status").asText("UNVERIFIED"));
                }
            }
        }
        flows.seedFlows(seed.path("flows"));
        flows.seedExecutions(seed.path("executions"));
        flows.seedApprovals(seed.path("approvals"));
        imports.seedTemplates(seed.path("importTemplates"));
    }
}
