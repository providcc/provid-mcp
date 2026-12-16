package cc.provid.mcp.data.infra.directory;

import static cc.provid.mcp.platform.Problem.require;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.spi.DirectoryProvider;

import com.fasterxml.jackson.databind.*;

import org.springframework.stereotype.Component;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

@Component
public class Contacts implements DirectoryProvider {
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String key) {
        return node.path(key).asText("");
    }

    private JsonNode list(JsonNode node, String key, boolean allowEmpty) {
        var value = node.path(key);
        if (allowEmpty && (value.isMissingNode() || value.isNull())) return json.createArrayNode();
        require(value.isArray(), "INCOMPLETE_PAGE");
        return value;
    }

    private JsonNode list(JsonNode node, String key) {
        return list(node, key, false);
    }

    public JsonNode fetch(String url, String bearer, Object payload) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (payload != null)
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(payload)));
        for (int i = 0; i < 3; i++) {
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var input = response.body()) {
                if (response.statusCode() == 429 || response.statusCode() >= 500) {
                    Thread.sleep(500L << i);
                    continue;
                }
                require(response.statusCode() == 200, "DIRECTORY_HTTP");
                byte[] bytes = input.readNBytes(8_000_001);
                require(bytes.length <= 8_000_000, "PAGE_TOO_LARGE");
                var data = json.readTree(bytes);
                require(
                        data.path("code").asInt(-1) == 0 || data.path("errcode").asInt(-1) == 0,
                        "DIRECTORY_ERROR");
                return data;
            }
        }
        throw new Problem(503, "RATE_LIMITED");
    }

    @Override
    public DirectorySnapshot snapshot(DirectorySource s) throws Exception {
        Batch batch = new Batch();
        switch (s.vendor()) {
            case "wecom" -> wecom(s, batch);
            case "feishu" -> feishu(s, batch);
            case "dingtalk" -> ding(s, batch);
            default -> throw new Problem(400, "UNKNOWN_DIRECTORY");
        }
        return batch.finish(s.version());
    }

    private void wecom(DirectorySource s, Batch b) throws Exception {
        String base = "https://qyapi.weixin.qq.com/cgi-bin/";
        var auth =
                fetch(
                        base
                                + "gettoken?corpid="
                                + enc(s.organization())
                                + "&corpsecret="
                                + enc(s.secret()),
                        null,
                        null);
        String rawToken = text(auth, "access_token");
        require(!rawToken.isBlank(), "DIRECTORY_AUTH");
        String token = enc(rawToken);
        var departments =
                fetch(
                        base + "department/list?access_token=" + token + "&id=" + enc(s.root()),
                        null,
                        null);
        for (var u : list(departments, "department"))
            b.unit(text(u, "id"), text(u, "name"), text(u, "parentid"));
        require(b.units.containsKey(s.root()), "ROOT_UNAVAILABLE");
        for (String dept : b.units.keySet()) {
            var users =
                    fetch(
                            base
                                    + "user/list?access_token="
                                    + token
                                    + "&department_id="
                                    + enc(dept)
                                    + "&fetch_child=0",
                            null,
                            null);
            for (var person : list(users, "userlist")) {
                DirectoryStatus status =
                        switch (person.path("status").asInt(-1)) {
                            case 1 -> DirectoryStatus.ACTIVE;
                            case 2, 5 -> DirectoryStatus.DISABLED;
                            default -> DirectoryStatus.REVIEW;
                        };
                b.person(
                        text(person, "userid").toLowerCase(Locale.ROOT),
                        text(person, "name"),
                        dept,
                        status);
            }
        }
    }

    private void feishu(DirectorySource s, Batch b) throws Exception {
        String base = "https://open.feishu.cn/open-apis/";
        var auth =
                fetch(
                        base + "auth/v3/tenant_access_token/internal",
                        null,
                        Map.of("app_id", s.app(), "app_secret", s.secret()));
        String token = text(auth, "tenant_access_token");
        require(!token.isBlank(), "DIRECTORY_AUTH");
        b.unit(s.root(), s.organization(), "");
        var todo = new ArrayDeque<>(List.of(s.root()));
        while (!todo.isEmpty()) {
            String dept = todo.remove();
            for (boolean units : List.of(true, false)) {
                String cursor = "";
                do {
                    b.page(dept + "/" + units + "/" + cursor);
                    String route =
                            units
                                    ? "departments/" + enc(dept) + "/children?fetch_child=false"
                                    : "users/find_by_department?department_id="
                                            + enc(dept)
                                            + "&user_id_type=open_id";
                    String url =
                            base
                                    + "contact/v3/"
                                    + route
                                    + "&department_id_type=open_department_id&page_size=50"
                                    + (cursor.isEmpty() ? "" : "&page_token=" + enc(cursor));
                    JsonNode data = fetch(url, token, null).path("data");
                    require(data.path("has_more").isBoolean(), "INCOMPLETE_PAGE");
                    boolean hasMore = data.path("has_more").asBoolean();
                    for (var item : list(data, "items", !hasMore)) {
                        if (units) {
                            String id = text(item, "open_department_id");
                            if (!b.units.containsKey(id)) todo.add(id);
                            b.unit(id, text(item, "name"), dept);
                        } else {
                            var flags = item.path("status");
                            DirectoryStatus status =
                                    flags.path("is_resigned").asBoolean()
                                                    || flags.path("is_frozen").asBoolean()
                                                    || flags.path("is_exited").asBoolean()
                                            ? DirectoryStatus.DISABLED
                                            : flags.path("is_activated").asBoolean()
                                                    ? DirectoryStatus.ACTIVE
                                                    : DirectoryStatus.REVIEW;
                            b.person(text(item, "open_id"), text(item, "name"), dept, status);
                        }
                    }
                    if (!hasMore) break;
                    cursor = text(data, "page_token");
                    require(!cursor.isBlank(), "MISSING_CURSOR");
                } while (true);
            }
        }
    }

    private void ding(DirectorySource s, Batch b) throws Exception {
        String base = "https://oapi.dingtalk.com/";
        var auth =
                fetch(
                        base + "gettoken?appkey=" + enc(s.app()) + "&appsecret=" + enc(s.secret()),
                        null,
                        null);
        String rawToken = text(auth, "access_token");
        require(!rawToken.isBlank(), "DIRECTORY_AUTH");
        String suffix = "?access_token=" + enc(rawToken);
        b.unit(s.root(), s.organization(), "");
        var todo = new ArrayDeque<>(List.of(s.root()));
        while (!todo.isEmpty()) {
            String dept = todo.remove();
            require(dept.matches("[0-9]+"), "INVALID_UNIT");
            long number = Long.parseLong(dept);
            var units =
                    fetch(
                            base + "topapi/v2/department/listsub" + suffix,
                            null,
                            Map.of("dept_id", number));
            for (var item : list(units, "result")) {
                String id = text(item, "dept_id");
                if (!b.units.containsKey(id)) todo.add(id);
                b.unit(id, text(item, "name"), dept);
            }
            long cursor = 0;
            do {
                b.page(dept + "/" + cursor);
                var data =
                        fetch(
                                        base + "topapi/v2/user/list" + suffix,
                                        null,
                                        Map.of("dept_id", number, "cursor", cursor, "size", 100))
                                .path("result");
                require(data.path("has_more").isBoolean(), "INCOMPLETE_PAGE");
                boolean hasMore = data.path("has_more").asBoolean();
                for (var item : list(data, "list", !hasMore)) {
                    DirectoryStatus status =
                            item.path("active").asBoolean()
                                    ? DirectoryStatus.ACTIVE
                                    : DirectoryStatus.REVIEW;
                    b.person(text(item, "userid"), text(item, "name"), dept, status);
                }
                if (!hasMore) break;
                cursor = data.path("next_cursor").asLong(-1);
                require(cursor >= 0, "MISSING_CURSOR");
            } while (true);
        }
    }
}
