package cc.provid.mcp.action.application;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.action.infra.ConnectionRepository;
import cc.provid.mcp.action.infra.ConnectionRepository.ConnectionRecord;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class ConnectionService {
    private static final Set<String> KINDS = Set.of(
            "sap_rfc", "soap", "http", "webhook", "postgres", "mysql", "doris", "oracle", "mssql",
            "sftp", "ftp", "smtp", "tcp", "kafka", "rabbitmq", "rocketmq", "mqtt", "jms", "dubbo",
            "im_bot", "data_mcp");
    private static final Pattern ENDPOINT = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://.+");

    private final ConnectionRepository repo;

    public ConnectionService(ConnectionRepository repo) {
        this.repo = repo;
    }

    public List<Map<String, Object>> list() {
        return repo.listPublic();
    }

    public Map<String, Object> create(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        String kind = str(body.get("kind")).trim();
        String endpoint = str(body.get("endpoint")).trim();
        if (name.length() < 2 || name.length() > 60) throw new Problem(400, "BAD_NAME", "连接名称需为 2–60 个字符");
        if (!KINDS.contains(kind)) throw new Problem(400, "BAD_KIND", "不支持的连接类型: " + kind);
        if (!ENDPOINT.matcher(endpoint).matches()) {
            throw new Problem(400, "BAD_ENDPOINT", "服务地址需包含协议前缀，例如 https://api.example.com 或 postgres://user@host:5432/db");
        }
        try {
            URI.create(endpoint);
        } catch (Exception e) {
            throw new Problem(400, "BAD_ENDPOINT", "服务地址格式不正确");
        }
        Map<String, Object> cfg = new LinkedHashMap<>();
        if (body.get("username") != null && !str(body.get("username")).isBlank()) cfg.put("username", str(body.get("username")).trim());
        if (body.get("password") != null && !str(body.get("password")).isBlank()) cfg.put("password", str(body.get("password")));
        if (body.get("options") instanceof Map<?, ?> opts) cfg.put("options", opts);
        return repo.create(name, kind, endpoint, cfg, str(body.get("description")).trim(), "UNVERIFIED");
    }

    public Map<String, Object> update(String id, Map<String, Object> body) {
        return repo.update(id, body);
    }

    public void delete(String id) {
        repo.delete(id);
    }

    public Map<String, Object> test(String id) {
        ConnectionRecord c = repo.require(id);
        long start = System.currentTimeMillis();
        boolean ok = false;
        String message;
        try {
            switch (c.kind()) {
                case "http", "webhook", "soap", "im_bot", "data_mcp" -> {
                    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
                    URI endpoint = URI.create(c.endpoint());
                    HttpRequest req;
                    if ("soap".equals(c.kind())) {
                        req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(4)).GET().build();
                    } else {
                        req = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(4)).GET().build();
                    }
                    HttpResponse<Void> resp = client.send(req, HttpResponse.BodyHandlers.discarding());
                    ok = resp.statusCode() < 500;
                    message = "服务可达 (HTTP " + resp.statusCode() + ")" + (ok ? "" : "，服务端暂时不可用");
                }
                case "tcp", "sftp", "ftp", "smtp", "kafka", "rabbitmq", "rocketmq", "mqtt", "jms", "dubbo" -> {
                    URI uri = URI.create(c.endpoint());
                    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
                    String host = uri.getHost();
                    int port = uri.getPort() > 0 ? uri.getPort() : switch (c.kind()) {
                        case "sftp" -> 22;
                        case "ftp" -> 21;
                        case "smtp" -> "smtps".equals(scheme) ? 465 : 25;
                        case "kafka" -> 9092;
                        case "rabbitmq" -> 5672;
                        case "rocketmq" -> 9876;
                        case "mqtt" -> 1883;
                        case "jms" -> 61616;
                        case "dubbo" -> 20880;
                        default -> 0;
                    };
                    if (host == null || port <= 0) throw new Problem(400, "BAD_ENDPOINT");
                    try (java.net.Socket socket = new java.net.Socket()) {
                        socket.connect(new java.net.InetSocketAddress(host, port), 4000);
                        ok = true;
                        message = "TCP 端口可达 " + host + ":" + port;
                    }
                }
                case "postgres", "mysql", "doris" -> {
                    String jdbcUrl = jdbcUrl(c.kind(), c.endpoint());
                    Properties props = new Properties();
                    if (c.config().get("username") != null) props.setProperty("user", String.valueOf(c.config().get("username")));
                    if (c.config().get("password") != null) props.setProperty("password", String.valueOf(c.config().get("password")));
                    DriverManager.setLoginTimeout(4);
                    try (Connection conn = DriverManager.getConnection(jdbcUrl, props)) {
                        ok = conn.isValid(2);
                        message = ok ? "JDBC 连接成功" : "数据库未通过校验";
                    }
                }
                case "sap_rfc" -> message = "SAP RFC 连接器需要扩展模块（SAP JCo），默认构建未包含";
                case "oracle", "mssql" -> message = "该 JDBC 驱动未包含在默认开源构建中，请使用扩展 profile";
                default -> message = "不支持的连接类型: " + c.kind();
            }
        } catch (Exception e) {
            ok = false;
            String raw = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            message = "连接失败: " + (raw.length() > 180 ? raw.substring(0, 180) + "…" : raw);
        }
        repo.updateStatus(id, ok ? "VERIFIED" : "UNVERIFIED");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("message", message);
        out.put("latencyMs", System.currentTimeMillis() - start);
        out.put("status", ok ? "VERIFIED" : "UNVERIFIED");
        return out;
    }

    private static String jdbcUrl(String kind, String endpoint) {
        if (endpoint.startsWith("jdbc:")) return endpoint;
        URI uri = URI.create(endpoint);
        String host = uri.getHost() == null ? "localhost" : uri.getHost();
        int port = uri.getPort();
        String db = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        return switch (kind) {
            case "postgres" -> "jdbc:postgresql://" + host + ":" + (port > 0 ? port : 5432) + "/" + db;
            default -> "jdbc:mariadb://" + host + ":" + (port > 0 ? port : 9030) + "/" + db;
        };
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
