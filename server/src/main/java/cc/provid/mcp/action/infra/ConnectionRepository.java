package cc.provid.mcp.action.infra;

import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class ConnectionRepository {
    public record ConnectionRecord(
            String id, String name, String kind, String endpoint,
            Map<String, Object> config, String status, String description,
            String createdAt, String updatedAt) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Crypto crypto;

    public ConnectionRepository(JdbcTemplate jdbc, ObjectMapper json, Crypto crypto) {
        this.jdbc = jdbc;
        this.json = json;
        this.crypto = crypto;
    }

    private ConnectionRecord map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Map<String, Object> cfg = new LinkedHashMap<>();
        String enc = rs.getString("config_enc");
        if (enc != null && !enc.isBlank()) {
            try {
                String dec = crypto.decrypt(enc, "connection:" + rs.getString("id"));
                if (!dec.isBlank()) {
                    cfg = json.readValue(dec, new TypeReference<Map<String, Object>>() {});
                }
            } catch (Exception e) {
                throw new IllegalStateException("Connection credentials cannot be decrypted", e);
            }
        }
        return new ConnectionRecord(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("kind"),
                rs.getString("endpoint"),
                cfg,
                rs.getString("status"),
                rs.getString("description"),
                rs.getString("created_at"),
                rs.getString("updated_at"));
    }

    public List<ConnectionRecord> list() {
        return jdbc.query("SELECT * FROM connections ORDER BY created_at DESC", this::map);
    }

    /** Public view: never exposes passwords/secrets. */
    public List<Map<String, Object>> listPublic() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ConnectionRecord c : list()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id());
            m.put("name", c.name());
            m.put("kind", c.kind());
            m.put("endpoint", c.endpoint());
            m.put("status", c.status());
            m.put("description", c.description());
            m.put("username", c.config().get("username"));
            m.put("hasCredentials", c.config().get("password") != null && !String.valueOf(c.config().get("password")).isBlank());
            m.put("createdAt", c.createdAt());
            m.put("updatedAt", c.updatedAt());
            out.add(m);
        }
        return out;
    }

    public Optional<ConnectionRecord> find(String id) {
        List<ConnectionRecord> rows = jdbc.query("SELECT * FROM connections WHERE id = ?", this::map, id);
        return rows.stream().findFirst();
    }

    public ConnectionRecord require(String id) {
        return find(id).orElseThrow(() -> new Problem(404, "CONNECTION_NOT_FOUND", "连接不存在: " + id));
    }

    public Map<String, Object> create(String name, String kind, String endpoint, Map<String, Object> config, String description, String status) {
        String id = "conn_" + Crypto.randomToken(5).replace("-", "").replace("_", "").toLowerCase();
        return createWithId(id, name, kind, endpoint, config, description, status);
    }

    public Map<String, Object> createWithId(String id, String name, String kind, String endpoint, Map<String, Object> config, String description, String status) {
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        String enc = config == null || config.isEmpty() ? "" : crypto.encrypt(write(config), "connection:" + id);
        jdbc.update(
                "INSERT INTO connections (id, name, kind, endpoint, config_enc, status, description, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                id, name, kind, endpoint, enc, status == null ? "unverified" : status,
                description == null ? "" : description, now, now);
        return publicView(require(id));
    }

    public Map<String, Object> update(String id, Map<String, Object> body) {
        ConnectionRecord existing = require(id);
        String name = body.get("name") != null ? String.valueOf(body.get("name")) : existing.name();
        String kind = body.get("kind") != null ? String.valueOf(body.get("kind")) : existing.kind();
        String endpoint = body.get("endpoint") != null ? String.valueOf(body.get("endpoint")) : existing.endpoint();
        String description = body.get("description") != null ? String.valueOf(body.get("description")) : existing.description();
        Map<String, Object> cfg = new LinkedHashMap<>(existing.config());
        if (body.get("username") != null) cfg.put("username", body.get("username"));
        if (body.get("password") != null && !String.valueOf(body.get("password")).isBlank()) {
            cfg.put("password", body.get("password"));
        }
        if (body.get("options") instanceof Map<?, ?> opts) {
            Map<String, Object> clean = new LinkedHashMap<>();
            opts.forEach((k, v) -> clean.put(String.valueOf(k), v));
            cfg.put("options", clean);
        }
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        jdbc.update(
                "UPDATE connections SET name=?, kind=?, endpoint=?, config_enc=?, description=?, updated_at=? WHERE id=?",
                name, kind, endpoint, crypto.encrypt(write(cfg), "connection:" + id), description, now, id);
        return publicView(require(id));
    }

    public void updateStatus(String id, String status) {
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        jdbc.update("UPDATE connections SET status=?, updated_at=? WHERE id=?", status, now, id);
    }

    public void delete(String id) {
        jdbc.update("DELETE FROM connections WHERE id=?", id);
    }

    public Map<String, Object> publicView(ConnectionRecord c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("name", c.name());
        m.put("kind", c.kind());
        m.put("endpoint", c.endpoint());
        m.put("status", c.status());
        m.put("description", c.description());
        m.put("username", c.config().get("username"));
        m.put("hasCredentials", c.config().get("password") != null && !String.valueOf(c.config().get("password")).isBlank());
        m.put("options", c.config().getOrDefault("options", Map.of()));
        m.put("createdAt", c.createdAt());
        m.put("updatedAt", c.updatedAt());
        return m;
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (Exception e) {
            throw new Problem(500, "JSON_ERROR", e.getMessage());
        }
    }
}
