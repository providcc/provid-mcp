package cc.provid.mcp.action.application;

import cc.provid.mcp.data.application.Queries;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.Map;

/** In-process source receipt verification; no cross-service callback or shared secret. */
@Component
public class SourceVerifier {
    private final Queries queries;

    public SourceVerifier(Queries queries) {
        this.queries = queries;
    }

    public void check(JsonNode dsl, String subject, Map<String, Object> input) {
        if (!dsl.has("dataSource")) return;
        JsonNode source = dsl.get("dataSource");
        var trace = input.get("sourceRequestId");
        var value = input.get(source.path("inputField").asText());
        if (!(trace instanceof String t) || t.isBlank()
                || !(value instanceof String || value instanceof Number))
            throw new Problem(403, "SOURCE_REQUIRED", "需要有效的查询来源凭证 sourceRequestId");
        if (!queries.verifyReceipt(t, subject, source.path("service").asText(),
                source.path("dataset").asText(), source.path("field").asText(), value.toString()))
            throw new Problem(403, "SOURCE_CHANGED", "查询来源已变化或失效，请重新查询并预演");
    }
}
