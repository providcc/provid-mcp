package cc.provid.mcp.platform;

import cc.provid.mcp.data.core.StateStore;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Personal keys and OAuth access tokens resolved into one effective Caller. */
@Service
@DependsOn("database")
public class TokenService {
    public static final Set<String> ALLOWED_SCOPES = Set.of("mcp:read", "mcp:sql", "mcp:write");

    private final JdbcTemplate jdbc;
    private final StateStore store;

    private record KeyRow(String id, String name, String prefix, String subject, String scopes,
                          Long expiresAt, boolean revoked, String createdAt, String lastUsedAt) {}

    public TokenService(JdbcTemplate jdbc, StateStore store) {
        this.jdbc = jdbc;
        this.store = store;
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    private static Set<String> splitScopes(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) return out;
        for (String s : raw.trim().split("[ ,]+")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    public Caller authenticateBearer(String header) {
        if (header == null || !header.startsWith("Bearer "))
            throw new Problem(401, "UNAUTHORIZED", "请使用 OAuth 2.0 令牌或个人访问密钥");
        String raw = header.substring(7).trim();
        if (raw.isBlank()) throw new Problem(401, "UNAUTHORIZED", "缺少访问令牌");
        String hash = Crypto.sha256Hex(raw);
        List<KeyRow> keys = jdbc.query("SELECT * FROM api_keys WHERE key_hash=? AND revoked=0", this::mapKey, hash);
        if (!keys.isEmpty()) {
            KeyRow key = keys.getFirst();
            checkKeyActive(key);
            Caller caller = buildCaller(key.id(), key, null);
            touch(key.id());
            return caller;
        }
        long epoch = Instant.now().getEpochSecond();
        List<Map<String, Object>> grants = jdbc.queryForList("""
                SELECT g.family,g.key_id,g.scope FROM oauth_grants g
                JOIN api_keys k ON k.id=g.key_id
                WHERE g.digest=? AND g.kind='access' AND g.expires>? AND k.revoked=0
                """, hash, epoch);
        if (!grants.isEmpty()) {
            Map<String, Object> grant = grants.getFirst();
            String keyId = String.valueOf(grant.get("key_id"));
            KeyRow key = keyRow(keyId);
            checkKeyActive(key);
            Caller caller = buildCaller(String.valueOf(grant.get("family")), key, String.valueOf(grant.get("scope")));
            touch(keyId);
            return caller;
        }
        throw new Problem(401, "UNAUTHORIZED", "访问令牌无效或已撤销");
    }

    /** Used by OAuth consent: only personal keys authenticate delegation, never console sessions. */
    public Caller personalKeyCaller(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer "))
            throw new Problem(401, "invalid_credentials", "请输入个人访问密钥");
        String raw = authorizationHeader.substring(7).trim();
        if (raw.isBlank()) throw new Problem(401, "invalid_credentials", "请输入个人访问密钥");
        List<KeyRow> keys = jdbc.query("SELECT * FROM api_keys WHERE key_hash=? AND revoked=0",
                this::mapKey, Crypto.sha256Hex(raw));
        if (keys.isEmpty()) throw new Problem(401, "invalid_credentials", "个人访问密钥无效或已吊销");
        KeyRow key = keys.getFirst();
        checkKeyActive(key);
        return buildCaller(key.id(), key, null);
    }

    /** Re-resolves a caller at approval/recovery time; keeps old console behavior for keyId "console". */
    public Caller caller(String keyId) {
        if (keyId == null) throw new Problem(403, "KEY_REVOKED");
        if (keyId.startsWith("oauth_")) {
            long epoch = Instant.now().getEpochSecond();
            List<Map<String, Object>> grants = jdbc.queryForList("""
                    SELECT key_id,scope FROM oauth_grants WHERE family=? AND kind='refresh' AND expires>?
                    """, keyId, epoch);
            if (grants.isEmpty()) throw new Problem(403, "GRANT_REVOKED", "授权已撤销或过期");
            Map<String, Object> grant = grants.getFirst();
            String keyIdValue = String.valueOf(grant.get("key_id"));
            KeyRow key = keyRow(keyIdValue);
            checkKeyActive(key);
            return buildCaller(keyId, key, String.valueOf(grant.get("scope")));
        }
        KeyRow key = keyRow(keyId);
        checkKeyActive(key);
        return buildCaller(keyId, key, null);
    }

    private Map<String, Object> objectValue(KeyRow key) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", key.id());
        m.put("name", key.name());
        m.put("prefix", key.prefix());
        m.put("subject", key.subject());
        m.put("scopes", new ArrayList<>(splitScopes(key.scopes())));
        m.put("expiresAt", key.expiresAt());
        m.put("revoked", key.revoked());
        m.put("createdAt", key.createdAt());
        m.put("lastUsedAt", key.lastUsedAt());
        return m;
    }

    private KeyRow keyRow(String id) {
        List<KeyRow> rows = jdbc.query("SELECT * FROM api_keys WHERE id=? AND revoked=0", this::mapKey, id);
        if (rows.isEmpty()) throw new Problem(403, "KEY_REVOKED", "密钥已撤销");
        return rows.getFirst();
    }

    private void checkKeyActive(KeyRow key) {
        if (key.revoked()) throw new Problem(403, "KEY_REVOKED", "密钥已撤销");
        if (key.expiresAt() != null && key.expiresAt() <= Instant.now().getEpochSecond())
            throw new Problem(403, "KEY_EXPIRED", "密钥已过期");
    }

    private Caller buildCaller(String callerKeyId, KeyRow key, String scopeOverride) {
        Integer subjectCount = jdbc.queryForObject("SELECT COUNT(*) FROM subjects WHERE name=? AND enabled=1",
                Integer.class, key.subject());
        if (subjectCount == null || subjectCount == 0)
            throw new Problem(403, "SUBJECT_DISABLED", "业务主体不存在或已停用");
        boolean mirrorEnabled = store.read(s -> {
            var mirror = s.users.get(key.subject());
            return mirror == null || mirror.enabled();
        });
        if (!mirrorEnabled) throw new Problem(403, "KEY_REVOKED", "主体在通讯录或数据域已停用");
        Set<String> scopes = splitScopes(key.scopes());
        if (scopeOverride != null) scopes.retainAll(splitScopes(scopeOverride));
        Map<String, Set<String>> flowRights = new LinkedHashMap<>();
        jdbc.query("SELECT flow_id,can_preview,can_execute FROM subject_action_grants WHERE subject=?",
                rs -> {
                    Set<String> rights = new LinkedHashSet<>();
                    if (rs.getInt("can_preview") != 0) {
                        rights.add("discover");
                        rights.add("preview");
                        rights.add("status");
                    }
                    if (rs.getInt("can_execute") != 0) {
                        rights.add("discover");
                        rights.add("execute");
                        rights.add("status");
                    }
                    if (!rights.isEmpty()) flowRights.put(rs.getString("flow_id"), Collections.unmodifiableSet(rights));
                }, key.subject());
        Map<String, Set<String>> templateRights = new LinkedHashMap<>();
        jdbc.query("SELECT template_id,can_preview,can_commit FROM subject_import_grants WHERE subject=?",
                rs -> {
                    Set<String> rights = new LinkedHashSet<>();
                    if (rs.getInt("can_preview") != 0) rights.add("preview");
                    if (rs.getInt("can_commit") != 0) rights.add("commit");
                    if (!rights.isEmpty()) templateRights.put(rs.getString("template_id"), Collections.unmodifiableSet(rights));
                }, key.subject());
        return new Caller(callerKeyId, key.subject(), Collections.unmodifiableSet(scopes),
                Collections.unmodifiableMap(flowRights), Collections.unmodifiableMap(templateRights));
    }

    private void touch(String keyId) {
        jdbc.update("UPDATE api_keys SET last_used_at=? WHERE id=?", now(), keyId);
    }

    private KeyRow mapKey(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Object expiresRaw = rs.getObject("expires_at");
        Long expires = expiresRaw instanceof Number n ? n.longValue() : null;
        return new KeyRow(rs.getString("id"), rs.getString("name"), rs.getString("key_prefix"),
                rs.getString("subject"), rs.getString("scopes"), expires,
                rs.getInt("revoked") != 0, rs.getString("created_at"), rs.getString("last_used_at"));
    }

    public List<Map<String, Object>> listKeys() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (KeyRow row : jdbc.query("SELECT * FROM api_keys ORDER BY created_at DESC", this::mapKey))
            out.add(objectValue(row));
        return out;
    }

    public Map<String, Object> createKey(Map<String, Object> body) {
        String name = body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
        if (name.isBlank()) name = "未命名密钥";
        if (name.length() > 60) throw new Problem(400, "BAD_REQUEST", "密钥名称过长");
        String subject = body.get("subject") == null ? "" : String.valueOf(body.get("subject")).trim();
        Integer subjectCount = jdbc.queryForObject("SELECT COUNT(*) FROM subjects WHERE name=?", Integer.class, subject);
        if (subjectCount == null || subjectCount == 0)
            throw new Problem(400, "UNKNOWN_SUBJECT", "业务主体不存在");
        Set<String> scopes = new LinkedHashSet<>();
        Object rawScopes = body.get("scopes");
        if (rawScopes instanceof List<?> list) {
            for (Object item : list) scopes.add(String.valueOf(item));
        } else if (rawScopes instanceof String s) {
            scopes.addAll(splitScopes(s));
        }
        if (scopes.isEmpty()) scopes.add("mcp:read");
        if (!ALLOWED_SCOPES.containsAll(scopes) || !scopes.contains("mcp:read"))
            throw new Problem(400, "INVALID_SCOPES", "权限范围必须包含 mcp:read，且仅支持 mcp:read / mcp:sql / mcp:write");
        Long expiresAt = null;
        Object daysRaw = body.get("expiresDays");
        if (daysRaw instanceof Number n && n.longValue() > 0) {
            expiresAt = Instant.now().getEpochSecond() + n.longValue() * 86400L;
        }
        String raw = "pmk_live_" + Crypto.randomToken(24);
        String id = "key_" + Crypto.randomToken(18).replace("-", "").replace("_", "").toLowerCase();
        String prefix = raw.substring(0, Math.min(16, raw.length()));
        String createdAt = now();
        jdbc.update("""
                INSERT INTO api_keys(id,name,key_prefix,key_hash,subject,scopes,expires_at,revoked,created_at)
                VALUES(?,?,?,?,?,?,?,0,?)
                """, id, name, prefix, Crypto.sha256Hex(raw), subject, String.join(",", scopes), expiresAt, createdAt);
        KeyRow row = keyRow(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", raw);
        out.put("record", objectValue(row));
        return out;
    }

    public void revokeKey(String id) {
        int changed = jdbc.update("UPDATE api_keys SET revoked=1 WHERE id=? AND revoked=0", id);
        if (changed == 0) throw new Problem(404, "KEY_NOT_FOUND", "API Key 不存在");
        jdbc.update("DELETE FROM oauth_grants WHERE key_id=?", id);
    }
}
