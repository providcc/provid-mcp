package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class SubflowRepository implements SubflowResolver {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SubflowRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Resolved resolve(String flowId) {
        if (flowId == null || flowId.isBlank())
            throw new Problem(422, "INVALID_SUBFLOW", "子流程 flowId 不能为空");
        List<Resolved> rows = jdbc.query("""
                SELECT f.id, f.name, f.dsl_json, f.risk_tier, p.revision
                FROM flows f JOIN published_versions p ON p.flow_id=f.id
                WHERE f.id=? AND f.status='PUBLISHED'
                """, (rs, i) -> {
            try {
                JsonNode dsl = json.readTree(rs.getString("dsl_json"));
                return new Resolved(rs.getString("id"), rs.getString("name"), rs.getString("revision"),
                        dsl, rs.getString("risk_tier"));
            } catch (Exception e) {
                throw new IllegalStateException("Subflow DSL is invalid", e);
            }
        }, flowId);
        if (rows.isEmpty())
            throw new Problem(422, "SUBPROCESS_NOT_PUBLISHED", "子流程不存在或尚未发布: " + flowId);
        return rows.getFirst();
    }
}
