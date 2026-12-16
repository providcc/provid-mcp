package cc.provid.mcp.platform;

import cc.provid.mcp.data.core.StateStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unified audit stream combining platform activity and the data-domain event log. */
@Service
@DependsOn("database")
public class AuditService {
    private static final Set<String> QUERY_ACTIONS = Set.of(
            "search_datasets", "describe_dataset", "query_metrics", "list_databases",
            "list_tables", "describe_table", "run_select");
    private final JdbcTemplate jdbc;
    private final StateStore store;
    private final ObjectMapper json;

    public AuditService(JdbcTemplate jdbc, StateStore store, ObjectMapper json) {
        this.jdbc = jdbc;
        this.store = store;
        this.json = json;
    }

    public void record(String actor, String actorType, String subject, String category,
                       String action, String target, String outcome, Object detail,
                       String client, long elapsedMs) {
        String detailJson = null;
        if (detail != null) {
            try {
                detailJson = json.writeValueAsString(detail);
            } catch (Exception e) {
                detailJson = "{\"error\":\"DETAIL_ENCODING_FAILED\"}";
            }
        }
        jdbc.update("""
                INSERT INTO audit_logs(id,stamp,actor,actor_type,subject,category,action,target,outcome,detail_json,client,elapsed_ms)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """, "aud_" + Crypto.randomToken(12), System.currentTimeMillis(),
                actor, actorType, subject, category, action, target, outcome, detailJson, client, elapsedMs);
    }

    public List<Map<String, Object>> list(int limit) {
        int cap = Math.max(1, Math.min(500, limit <= 0 ? 200 : limit));
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query("""
                SELECT id,stamp,actor,actor_type,subject,category,action,target,outcome,detail_json,client,elapsed_ms
                FROM audit_logs ORDER BY stamp DESC,id DESC LIMIT ?
                """, rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString("id"));
            m.put("time", rs.getLong("stamp"));
            m.put("actor", rs.getString("actor"));
            m.put("actorType", rs.getString("actor_type"));
            m.put("subject", rs.getString("subject"));
            m.put("category", rs.getString("category"));
            m.put("action", rs.getString("action"));
            m.put("target", rs.getString("target"));
            m.put("outcome", rs.getString("outcome"));
            m.put("detail", parse(rs.getString("detail_json")));
            m.put("client", rs.getString("client"));
            m.put("elapsedMs", rs.getLong("elapsed_ms"));
            m.put("source", "platform");
            out.add(m);
        }, cap);
        for (StateStore.Event e : store.audit(cap)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("time", e.time());
            m.put("actor", e.user());
            m.put("actorType", "SUBJECT");
            m.put("subject", e.user());
            m.put("category", QUERY_ACTIONS.contains(e.action()) ? "DATA_QUERY" : "DATA_GOVERNANCE");
            m.put("action", e.action());
            m.put("target", e.dataset() != null ? e.dataset() : e.service());
            m.put("outcome", e.outcome());
            Map<String, Object> detail = new LinkedHashMap<>();
            if (e.service() != null && !e.service().isBlank()) detail.put("service", e.service());
            if (e.principal() != null && !e.principal().isBlank()) detail.put("principal", e.principal());
            detail.put("rows", e.rows());
            if (e.truncation() != null) detail.put("truncation", e.truncation());
            m.put("detail", detail);
            m.put("client", e.client());
            m.put("elapsedMs", e.elapsedMs());
            m.put("source", "data");
            out.add(m);
        }
        out.sort(Comparator.comparingLong((Map<String, Object> m) -> ((Number) m.get("time")).longValue()).reversed());
        return out.size() > cap ? new ArrayList<>(out.subList(0, cap)) : out;
    }

    private Object parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return json.readValue(raw, Object.class);
        } catch (Exception e) {
            return raw;
        }
    }
}
