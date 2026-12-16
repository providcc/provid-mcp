package cc.provid.mcp.platform;

import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Console users, BCrypt passwords and persistent HttpOnly sessions. */
@Service
@DependsOn("database")
public class AuthService {
    private static final Set<String> ROLES = Set.of("ADMIN", "OPERATOR", "AUDITOR");
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);
    private final Duration sessionTtl;

    public record PlatformUser(String name, String role, boolean admin, boolean enabled, long version) {}

    public AuthService(JdbcTemplate jdbc,
                       @org.springframework.beans.factory.annotation.Value("${provid-mcp.admin-password:}") String adminPassword,
                       @org.springframework.beans.factory.annotation.Value("${provid-mcp.session-hours:24}") long sessionHours) {
        this.jdbc = jdbc;
        this.sessionTtl = Duration.ofHours(sessionHours <= 0 ? 24 : sessionHours);
        if (adminPassword == null || adminPassword.isBlank() || adminPassword.length() < 12)
            throw new IllegalArgumentException("Set PROVID_MCP_ADMIN_PASSWORD (12+ characters)");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        if (count == null || count == 0) {
            String now = now();
            jdbc.update("INSERT INTO users(username,password_hash,role,enabled,version,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                    "admin", hash(adminPassword), "ADMIN", 1, 1, now, now);
        }
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    public String hash(String password) {
        Problem.require(
                password != null && password.length() >= 12
                        && password.getBytes(StandardCharsets.UTF_8).length <= 72,
                "PASSWORD_LENGTH_12_TO_72_BYTES");
        return bcrypt.encode(password);
    }

    public String login(String username, String password) {
        String name = username == null || username.isBlank() ? "admin" : username.trim();
        Map<String, Object> row = row(name);
        if (row == null
                || ((Number) row.get("enabled")).intValue() == 0
                || password == null
                || !bcrypt.matches(password, str(row.get("password_hash"))))
            throw new Problem(401, "INVALID_LOGIN", "用户名或密码不正确");
        long nowEpoch = Instant.now().getEpochSecond();
        jdbc.update("DELETE FROM sessions WHERE expires<=?", nowEpoch);
        String token = Crypto.randomToken(32);
        jdbc.update("INSERT INTO sessions(digest,username,expires,created_at) VALUES(?,?,?,?)",
                Crypto.sha256Hex(token), name, nowEpoch + sessionTtl.toSeconds(), now());
        return token;
    }

    public PlatformUser userForToken(String token) {
        if (token == null || token.isBlank()) throw new Problem(401, "UNAUTHORIZED", "请先登录控制台");
        List<PlatformUser> rows = jdbc.query("""
                SELECT u.username, u.role, u.enabled, u.version FROM sessions s
                JOIN users u ON u.username=s.username
                WHERE s.digest=? AND s.expires>? AND u.enabled=1
                """, (rs, i) -> new PlatformUser(rs.getString(1), rs.getString(2),
                "ADMIN".equals(rs.getString(2)), true, rs.getLong(4)),
                Crypto.sha256Hex(token), Instant.now().getEpochSecond());
        if (rows.isEmpty()) throw new Problem(401, "UNAUTHORIZED", "请先登录控制台");
        return rows.getFirst();
    }

    public void logout(String token) {
        if (token != null && !token.isBlank())
            jdbc.update("DELETE FROM sessions WHERE digest=?", Crypto.sha256Hex(token));
    }

    public Map<String, Object> currentUserView(PlatformUser user) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("name", user.name());
        u.put("role", user.role().toLowerCase());
        u.put("admin", user.admin());
        return Map.of("user", u);
    }

    public List<Map<String, Object>> listUsers() {
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query("SELECT username,role,enabled,version,created_at,updated_at FROM users ORDER BY created_at,username", rs -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("name", rs.getString("username"));
            m.put("role", rs.getString("role").toLowerCase());
            m.put("admin", "ADMIN".equals(rs.getString("role")));
            m.put("enabled", rs.getInt("enabled") != 0);
            m.put("version", rs.getLong("version"));
            m.put("createdAt", rs.getString("created_at"));
            m.put("updatedAt", rs.getString("updated_at"));
            out.add(m);
        });
        return out;
    }

    public Map<String, Object> createUser(String actor, Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        String password = str(body.get("password"));
        String role = str(body.get("role")).trim().toUpperCase();
        if (role.isBlank()) role = "OPERATOR";
        Problem.require(name.matches("[A-Za-z_][A-Za-z0-9_.-]{0,63}"), "INVALID_USERNAME");
        Problem.require(ROLES.contains(role), "INVALID_ROLE");
        String now = now();
        try {
            jdbc.update("INSERT INTO users(username,password_hash,role,enabled,version,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                    name, hash(password), role, 1, 1, now, now);
        } catch (DuplicateKeyException e) {
            throw new Problem(409, "USER_EXISTS", "用户已存在");
        }
        return userView(name);
    }

    public Map<String, Object> setEnabled(String actor, String name, boolean enabled) {
        Map<String, Object> row = row(name);
        if (row == null) throw new Problem(404, "USER_NOT_FOUND", "用户不存在");
        if (!enabled && actor.equals(name))
            throw new Problem(400, "CANNOT_DISABLE_SELF", "不能停用当前登录用户");
        jdbc.update("UPDATE users SET enabled=?, version=version+1, updated_at=? WHERE username=?",
                enabled ? 1 : 0, now(), name);
        if (!enabled) jdbc.update("DELETE FROM sessions WHERE username=?", name);
        return userView(name);
    }

    public void changePassword(String name, String current, String next) {
        Map<String, Object> row = row(name);
        if (row == null || !bcrypt.matches(str(current), str(row.get("password_hash"))))
            throw new Problem(400, "INVALID_PASSWORD", "当前密码不正确");
        String nextHash = hash(next);
        jdbc.update("UPDATE users SET password_hash=?, version=version+1, updated_at=? WHERE username=?",
                nextHash, now(), name);
        jdbc.update("DELETE FROM sessions WHERE username=?", name);
    }

    public Map<String, Object> userView(String name) {
        Map<String, Object> row = row(name);
        if (row == null) throw new Problem(404, "USER_NOT_FOUND", "用户不存在");
        var m = new LinkedHashMap<String, Object>();
        m.put("name", row.get("username"));
        m.put("role", str(row.get("role")).toLowerCase());
        m.put("admin", "ADMIN".equals(row.get("role")));
        m.put("enabled", ((Number) row.get("enabled")).intValue() != 0);
        m.put("version", ((Number) row.get("version")).longValue());
        m.put("createdAt", row.get("created_at"));
        m.put("updatedAt", row.get("updated_at"));
        return m;
    }

    private Map<String, Object> row(String name) {
        var rows = jdbc.queryForList("SELECT * FROM users WHERE username=?", name);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
