package cc.provid.mcp.api;

import cc.provid.mcp.platform.Crypto;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.platform.TokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

import static cc.provid.mcp.platform.Crypto.sha256Hex;

/** One pre-registered OAuth client with PKCE, rotating refresh tokens and family revocation. */
@RestController
public final class PlatformOAuthController {
    private static final List<String> SCOPES = List.of("mcp:read", "mcp:sql", "mcp:write");
    private final TokenService tokens;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final String issuer, resource, client, redirect, secret;

    public PlatformOAuthController(TokenService tokens, JdbcTemplate db, TransactionTemplate tx,
                                   @Value("${provid-mcp.public-url}") String issuer,
                                   @Value("${provid-mcp.client}") String client,
                                   @Value("${provid-mcp.redirect}") String redirect,
                                   @Value("${provid-mcp.client-secret}") String secret) {
        this.tokens = tokens;
        this.db = db;
        this.tx = tx;
        this.issuer = issuer.replaceFirst("/$", "");
        this.resource = this.issuer + "/mcp";
        this.client = client;
        this.redirect = redirect;
        this.secret = secret;
        if (!redirect.isBlank()) {
            URI u = URI.create(redirect);
            if (client.isBlank() || u.getHost() == null || u.getFragment() != null || u.getUserInfo() != null
                    || !("https".equals(u.getScheme()) || ("http".equals(u.getScheme())
                    && Set.of("127.0.0.1", "localhost").contains(u.getHost()))))
                throw new IllegalArgumentException("INVALID_REDIRECT");
        }
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static void check(boolean valid, String error) {
        if (!valid) throw new Problem(400, error);
    }

    public String metadataUrl() {
        return issuer + "/.well-known/oauth-protected-resource/mcp";
    }

    @GetMapping({"/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource"})
    Object metadata() {
        return Map.of("resource", resource, "authorization_servers", List.of(issuer), "scopes_supported", SCOPES);
    }

    @GetMapping("/.well-known/oauth-authorization-server")
    Object discovery() {
        return Map.of("issuer", issuer, "authorization_endpoint", issuer + "/oauth/authorize",
                "token_endpoint", issuer + "/oauth/token", "revocation_endpoint", issuer + "/oauth/revoke",
                "response_types_supported", List.of("code"), "code_challenge_methods_supported", List.of("S256"),
                "grant_types_supported", List.of("authorization_code", "refresh_token"),
                "token_endpoint_auth_methods_supported", secret.isEmpty() ? List.of("none") : List.of("client_secret_post", "client_secret_basic"),
                "authorization_response_iss_parameter_supported", true, "scopes_supported", SCOPES);
    }

    private List<String> requestedScopes(Map<String, String> f) {
        List<String> scopes = List.of(f.getOrDefault("scope", "mcp:read").split(" +"));
        check(scopes.contains("mcp:read") && SCOPES.containsAll(scopes) && new HashSet<>(scopes).size() == scopes.size(), "invalid_scope");
        return scopes;
    }

    private String validate(Map<String, String> f) {
        check(!redirect.isBlank() && client.equals(f.get("client_id")), "invalid_client");
        check(resource.equals(f.get("resource")), "invalid_target");
        check(redirect.equals(f.get("redirect_uri")) && "code".equals(f.get("response_type"))
                && "S256".equals(f.get("code_challenge_method"))
                && f.getOrDefault("code_challenge", "").matches("[a-zA-Z0-9_-]{43}")
                && !f.getOrDefault("state", "").isBlank(), "invalid_request");
        List<String> scopes = requestedScopes(f);
        return SCOPES.stream().filter(scopes::contains).reduce((a, b) -> a + " " + b).orElseThrow();
    }

    @GetMapping("/oauth/authorize")
    ResponseEntity<?> authorize(@RequestParam Map<String, String> f) {
        validate(f);
        var dest = UriComponentsBuilder.fromPath("/").queryParam("consent", "1");
        for (String k : List.of("client_id", "redirect_uri", "resource", "state", "code_challenge",
                "code_challenge_method", "scope", "response_type"))
            if (f.containsKey(k)) dest.queryParam(k, "{" + k + "}");
        return ResponseEntity.status(302).location(dest.encode().buildAndExpand(f).toUri()).build();
    }

    @PostMapping(value = "/oauth/authorize", consumes = "application/json")
    Object consent(@RequestHeader(value = "Authorization", required = false) String header, @RequestBody Map<String, String> f) {
        String scope = validate(f);
        var caller = tokens.personalKeyCaller(header);
        var requested = new LinkedHashSet<>(List.of(scope.split(" ")));
        if (!caller.scopes().containsAll(requested))
            throw new Problem(400, "invalid_scope", "个人密钥权限不足以授予所请求的范围");
        if (!"yes".equals(f.get("approve")))
            return Map.of("subject", caller.subject(), "flows", caller.flows(), "templates", caller.templates(),
                    "permissions", caller.rights(), "scopes", caller.scopes(), "scope", scope,
                    "client", client, "redirect", redirect, "issuer", issuer);
        db.update("DELETE FROM oauth_grants WHERE expires<=?", now());
        String family = "oauth_" + Crypto.randomToken(18);
        String code = issue("code", family, caller.keyId(), scope, f.get("code_challenge"), 120);
        return Map.of("location", UriComponentsBuilder.fromUriString(redirect)
                .queryParam("iss", "{iss}").queryParam("code", code).queryParam("state", "{state}")
                .encode().buildAndExpand(Map.of("iss", issuer, "state", f.get("state"))).toUriString());
    }

    private String issue(String kind, String family, String key, String scope, String challenge, long ttl) {
        String token = Crypto.randomToken(32);
        db.update("""
                INSERT INTO oauth_grants(digest,kind,family,key_id,scope,challenge,client,redirect,resource,expires)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                """, sha256Hex(token), kind, family, key, scope, challenge, client, redirect, resource, now() + ttl);
        return token;
    }

    private void clientAuth(Map<String, String> f, String auth) {
        String id = f.get("client_id"), password = f.getOrDefault("client_secret", "");
        if (auth != null) {
            check(!secret.isEmpty() && auth.startsWith("Basic "), "invalid_client");
            try {
                String[] pair = new String(Base64.getDecoder().decode(auth.substring(6)), StandardCharsets.UTF_8).split(":", 2);
                check(pair.length == 2 && (id == null || id.equals(pair[0])), "invalid_client");
                id = pair[0];
                password = pair[1];
            } catch (IllegalArgumentException bad) {
                throw new Problem(400, "invalid_client");
            }
        }
        check(!redirect.isBlank() && client.equals(id) && Crypto.constantTimeEquals(secret, password), "invalid_client");
    }

    @PostMapping(value = "/oauth/token", consumes = "application/x-www-form-urlencoded")
    Object token(@RequestParam Map<String, String> f, @RequestHeader(value = "Authorization", required = false) String auth) throws Exception {
        clientAuth(f, auth);
        check(resource.equals(f.get("resource")), "invalid_target");
        boolean code = "authorization_code".equals(f.get("grant_type"));
        check(code || "refresh_token".equals(f.get("grant_type")), "unsupported_grant_type");
        String digest = sha256Hex(f.getOrDefault(code ? "code" : "refresh_token", ""));
        String verifier = f.getOrDefault("code_verifier", "");
        if (code) check(redirect.equals(f.get("redirect_uri")) && verifier.matches("[a-zA-Z0-9._~-]{43,128}"), "invalid_grant");
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        var result = tx.execute(status -> {
            // Claim first so simultaneous refreshes cannot mint two live branches.
            int changed = db.update("""
                    UPDATE oauth_grants SET kind='used' WHERE digest=? AND kind=? AND expires>?
                    AND client=? AND redirect=? AND resource=? AND challenge=?
                    """, digest, code ? "code" : "refresh", now(), client, redirect, resource, code ? challenge : "");
            if (changed == 0) {
                if (!code) db.update("""
                        DELETE FROM oauth_grants WHERE family IN
                        (SELECT family FROM oauth_grants WHERE digest=? AND kind='used' AND challenge='' AND expires>?)
                        """, digest, now());
                return null;
            }
            var row = db.queryForMap("SELECT * FROM oauth_grants WHERE digest=?", digest);
            String key = (String) row.get("key_id"), family = (String) row.get("family"), scope = (String) row.get("scope");
            check(db.queryForObject("SELECT COUNT(*) FROM api_keys WHERE id=? AND revoked=0", Integer.class, key) == 1, "invalid_grant");
            check(!f.containsKey("scope") || f.get("scope").equals(scope), "invalid_scope");
            db.update("DELETE FROM oauth_grants WHERE expires<=?", now());
            return Map.of("access_token", issue("access", family, key, scope, "", 900),
                    "refresh_token", issue("refresh", family, key, scope, "", 30 * 86400),
                    "token_type", "Bearer", "expires_in", 900, "scope", scope);
        });
        check(result != null, "invalid_grant");
        return result;
    }

    @PostMapping(value = "/oauth/revoke", consumes = "application/x-www-form-urlencoded")
    void revoke(@RequestParam Map<String, String> f, @RequestHeader(value = "Authorization", required = false) String auth) {
        if (!secret.isEmpty() || f.containsKey("client_id")) clientAuth(f, auth);
        db.update("DELETE FROM oauth_grants WHERE family IN (SELECT family FROM oauth_grants WHERE digest=? AND client=?)",
                sha256Hex(f.getOrDefault("token", "")), client);
    }
}
