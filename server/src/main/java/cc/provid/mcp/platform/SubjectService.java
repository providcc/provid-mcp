package cc.provid.mcp.platform;

import cc.provid.mcp.data.core.StateStore;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unified business subject: data bindings, action flow grants and import template grants. */
@Service
@DependsOn("database")
public class SubjectService {
    private final JdbcTemplate jdbc;
    private final StateStore store;

    public SubjectService(JdbcTemplate jdbc, StateStore store) {
        this.jdbc = jdbc;
        this.store = store;
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static boolean bool(Object o) {
        if (o instanceof Boolean b) return b;
        return o != null && ("true".equalsIgnoreCase(String.valueOf(o)) || "1".equals(String.valueOf(o)));
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query("SELECT * FROM subjects ORDER BY name", rs -> {
            out.add(detail(rs.getString("name")));
        });
        return out;
    }

    public Map<String, Object> get(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM subjects WHERE name=?", Integer.class, name);
        if (count == null || count == 0) throw new Problem(404, "SUBJECT_NOT_FOUND", "业务主体不存在");
        return detail(name);
    }

    private Map<String, Object> detail(String name) {
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM subjects WHERE name=?", name);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", row.get("name"));
        m.put("description", str(row.get("description")));
        m.put("enabled", ((Number) row.get("enabled")).intValue() != 0);
        m.put("createdAt", row.get("created_at"));
        m.put("updatedAt", row.get("updated_at"));
        List<Map<String, Object>> flows = new ArrayList<>();
        jdbc.query("SELECT flow_id,can_preview,can_execute FROM subject_action_grants WHERE subject=? ORDER BY flow_id",
                rs -> {
                    var g = new LinkedHashMap<String, Object>();
                    g.put("flowId", rs.getString("flow_id"));
                    g.put("preview", rs.getInt("can_preview") != 0);
                    g.put("execute", rs.getInt("can_execute") != 0);
                    flows.add(g);
                }, name);
        m.put("flows", flows);
        List<Map<String, Object>> templates = new ArrayList<>();
        jdbc.query("SELECT template_id,can_preview,can_commit FROM subject_import_grants WHERE subject=? ORDER BY template_id",
                rs -> {
                    var g = new LinkedHashMap<String, Object>();
                    g.put("templateId", rs.getString("template_id"));
                    g.put("preview", rs.getInt("can_preview") != 0);
                    g.put("commit", rs.getInt("can_commit") != 0);
                    templates.add(g);
                }, name);
        m.put("templates", templates);
        Map<String, Object> bindings = store.read(s -> {
            Map<String, Object> b = new LinkedHashMap<>();
            String prefix = name + "/";
            s.bindings.forEach((key, principal) -> {
                if (key.startsWith(prefix)) b.put(key.substring(prefix.length()), principal);
            });
            return b;
        });
        m.put("dataBindings", bindings);
        return m;
    }

    public Map<String, Object> create(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        if (!name.matches("[A-Za-z_][A-Za-z0-9_.-]{0,62}"))
            throw new Problem(400, "INVALID_SUBJECT", "主体名称需以字母或下划线开头，仅含字母、数字、点、横线和下划线");
        String description = str(body.get("description")).trim();
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM subjects WHERE name=?", Integer.class, name);
        if (existing != null && existing > 0)
            throw new Problem(409, "SUBJECT_EXISTS", "业务主体已存在");
        String now = now();
        jdbc.update("INSERT INTO subjects(name,description,enabled,created_at,updated_at) VALUES(?,?,1,?,?)",
                name, description, now, now);
        syncDataUser(name, true);
        return detail(name);
    }

    public Map<String, Object> update(String name, Map<String, Object> body) {
        Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM subjects WHERE name=?", Integer.class, name);
        if (existing == null || existing == 0) throw new Problem(404, "SUBJECT_NOT_FOUND", "业务主体不存在");
        Map<String, Object> current = jdbc.queryForMap("SELECT * FROM subjects WHERE name=?", name);
        String description = body.containsKey("description") ? str(body.get("description")).trim() : str(current.get("description"));
        boolean enabled = body.containsKey("enabled") ? bool(body.get("enabled")) : ((Number) current.get("enabled")).intValue() != 0;
        jdbc.update("UPDATE subjects SET description=?,enabled=?,updated_at=? WHERE name=?",
                description, enabled ? 1 : 0, now(), name);
        if (body.containsKey("flows")) {
            Object raw = body.get("flows");
            if (!(raw instanceof List<?> list)) throw new Problem(400, "INVALID_GRANTS", "flows 必须是数组");
            jdbc.update("DELETE FROM subject_action_grants WHERE subject=?", name);
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> g)) throw new Problem(400, "INVALID_GRANTS");
                String flowId = str(g.get("flowId")).trim();
                if (flowId.isEmpty()) continue;
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM flows WHERE id=?", Integer.class, flowId);
                if (count == null || count == 0) throw new Problem(400, "UNKNOWN_FLOW", "流程不存在: " + flowId);
                boolean preview = bool(g.containsKey("preview") ? g.get("preview") : g.get("canPreview"));
                boolean execute = bool(g.containsKey("execute") ? g.get("execute") : g.get("canExecute"));
                if (!preview && !execute) continue;
                jdbc.update("INSERT OR REPLACE INTO subject_action_grants(subject,flow_id,can_preview,can_execute) VALUES(?,?,?,?)",
                        name, flowId, preview ? 1 : 0, execute ? 1 : 0);
            }
        }
        if (body.containsKey("templates")) {
            Object raw = body.get("templates");
            if (!(raw instanceof List<?> list)) throw new Problem(400, "INVALID_GRANTS", "templates 必须是数组");
            jdbc.update("DELETE FROM subject_import_grants WHERE subject=?", name);
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> g)) throw new Problem(400, "INVALID_GRANTS");
                String templateId = str(g.get("templateId")).trim();
                if (templateId.isEmpty()) continue;
                Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM import_templates WHERE id=?", Integer.class, templateId);
                if (count == null || count == 0) throw new Problem(400, "UNKNOWN_TEMPLATE", "导入模板不存在: " + templateId);
                boolean preview = bool(g.containsKey("preview") ? g.get("preview") : g.get("canPreview"));
                boolean commit = bool(g.containsKey("commit") ? g.get("commit") : g.get("canCommit"));
                if (!preview && !commit) continue;
                jdbc.update("INSERT OR REPLACE INTO subject_import_grants(subject,template_id,can_preview,can_commit) VALUES(?,?,?,?)",
                        name, templateId, preview ? 1 : 0, commit ? 1 : 0);
            }
        }
        syncDataUser(name, enabled);
        return detail(name);
    }

    /** Mirrors subject enablement into the data-domain user map without touching auth tokens. */
    private void syncDataUser(String name, boolean enabled) {
        store.write(s -> {
            var old = s.users.get(name);
            if (old == null) {
                s.users.put(name, new StateStore.User("", false, enabled, 1));
                s.change("system", "subject." + (enabled ? "enable" : "disable") + ":" + name);
            } else if (old.enabled() != enabled) {
                s.users.put(name, new StateStore.User(old.passwordHash(), false, enabled, old.version() + 1));
                s.change("system", "subject." + (enabled ? "enable" : "disable") + ":" + name);
            }
            return null;
        });
    }
}
