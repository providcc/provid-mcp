package cc.provid.mcp.platform;

import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;

/** One security filter for console sessions (/api/**), OAuth endpoints and MCP bearer credentials. */
@Configuration
public class SecurityConfig {

    @Bean
    FilterRegistrationBean<Filter> providMcpSecurityFilter(
            AuthService auth, TokenService tokens,
            @Value("${provid-mcp.public-url:http://localhost:8080}") String publicUrl) {
        String origin = publicUrl.replaceFirst("/$", "");
        String metadata = origin + "/.well-known/oauth-protected-resource/mcp";
        FilterRegistrationBean<Filter> reg = new FilterRegistrationBean<>();
        reg.setOrder(-20);
        reg.addUrlPatterns("/*");
        reg.setFilter((request, response, chain) -> {
            HttpServletRequest req = (HttpServletRequest) request;
            HttpServletResponse res = (HttpServletResponse) response;
            res.setHeader("X-Content-Type-Options", "nosniff");
            res.setHeader("X-Frame-Options", "DENY");
            res.setHeader("Referrer-Policy", "no-referrer");
            String requestOrigin = req.getHeader("Origin");
            if (requestOrigin != null && !origin.equals(requestOrigin.replaceFirst("/$", ""))) {
                res.setStatus(403);
                res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"error\":\"ORIGIN_DENIED\",\"message\":\"请求来源不被允许\"}");
                return;
            }
            if (req.getContentLengthLong() > 131072) {
                res.setStatus(413);
                res.setContentType("application/json;charset=UTF-8");
                res.getWriter().write("{\"error\":\"PAYLOAD_TOO_LARGE\",\"message\":\"请求体过大\"}");
                return;
            }
            String path = req.getServletPath();
            if (path.startsWith("/api/") || path.equals("/mcp") || path.startsWith("/oauth/")) {
                res.setHeader("Cache-Control", "no-store");
            }
            boolean isApi = path.startsWith("/api/");
            if (isApi) {
                if ((req.getMethod().equalsIgnoreCase("GET") && (path.equals("/api/health") || path.equals("/api/auth/me")))
                        || (req.getMethod().equalsIgnoreCase("POST") && path.equals("/api/auth/login"))
                        || (req.getMethod().equalsIgnoreCase("POST") && path.startsWith("/api/action/callbacks/"))) {
                    chain.doFilter(request, response);
                    return;
                }
                String token = cookie(req, "pm_session");
                if (token != null) {
                    try {
                        var user = auth.userForToken(token);
                        req.setAttribute("platformUser", user);
                        chain.doFilter(request, response);
                        return;
                    } catch (Problem ignored) {
                    }
                }
                unauthorized(res, "请先登录控制台");
                return;
            }
            if (path.equals("/mcp")) {
                try {
                    String bearer = req.getHeader("Authorization");
                    Caller caller = tokens.authenticateBearer(bearer);
                    req.setAttribute("caller", caller);
                    req.setAttribute("response", res);
                    chain.doFilter(request, response);
                } catch (Problem p) {
                    res.setHeader("WWW-Authenticate", "Bearer resource_metadata=\"" + metadata + "\"");
                    unauthorized(res, p.getMessage() == null ? "请使用 OAuth 2.0 令牌或个人访问密钥" : p.getMessage());
                }
                return;
            }
            chain.doFilter(request, response);
        });
        return reg;
    }

    public static String cookie(HttpServletRequest req, String name) {
        if (req.getCookies() == null) return null;
        for (Cookie c : req.getCookies()) if (name.equals(c.getName())) return c.getValue();
        return null;
    }

    private static void unauthorized(HttpServletResponse res, String message) throws IOException {
        res.setStatus(401);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"error\":\"UNAUTHORIZED\",\"message\":\"" + message + "\"}");
    }
}
