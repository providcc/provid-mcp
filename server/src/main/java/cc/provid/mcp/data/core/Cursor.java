package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.require;

import java.util.*;

public record Cursor(String fingerprint, long expires, List<String> last, String batch) {
    // Ephemeral key: all outstanding cursors expire on restart.
    private static final Secrets KEY =
            new Secrets(
                    Base64.getEncoder()
                            .encodeToString(Base64.getUrlDecoder().decode(Secrets.random())));

    public static boolean stable(Access a, QueryPlan plan) {
        var r = a.release();
        return r.dataVersion() != null
                && !r.dataVersion().isBlank()
                && r.primaryKey() != null
                && plan.metrics().stream().noneMatch(Metric::snapshot)
                && plan.fields().contains(r.primaryKey())
                && !plan.explicitLimit()
                && plan.order().stream().anyMatch(k -> r.primaryKey().equals(k.column()))
                && plan.order().stream().allMatch(k -> plan.fields().contains(k.column()));
    }

    private static String fingerprint(Access a, QueryPlan plan) throws Exception {
        return Secrets.digest(
                StateStore.JSON.writeValueAsString(
                        List.of(
                                a.actor().user(),
                                a.actor().version(),
                                a.source(),
                                a.principalId(),
                                a.principal().version(),
                                a.release(),
                                a.catalogVersion(),
                                plan)));
    }

    public static String issue(Access a, QueryPlan plan, Map<String, Object> row, String batch) {
        try {
            var cursor =
                    new Cursor(
                            fingerprint(a, plan),
                            Auth.now() + 900,
                            plan.order().stream()
                                    .map(k -> Objects.toString(row.get(k.column()), null))
                                    .toList(),
                            batch);
            String encoded =
                    Base64.getUrlEncoder()
                            .withoutPadding()
                            .encodeToString(KEY.seal(StateStore.JSON.writeValueAsBytes(cursor)));
            require(encoded.length() <= 4096, "UNSTABLE_ORDER");
            return encoded;
        } catch (Exception e) {
            throw new Problem(400, "UNSTABLE_ORDER");
        }
    }

    public static QueryPlan resume(Access a, QueryPlan plan, String raw) {
        if (raw == null) return plan;
        try {
            var cursor =
                    StateStore.JSON.readValue(
                            KEY.open(Base64.getUrlDecoder().decode(raw)), Cursor.class);
            require(
                    stable(a, plan)
                            && cursor.expires > Auth.now()
                            && cursor.fingerprint.equals(fingerprint(a, plan)),
                    "CURSOR_INVALID");
            return new QueryPlan(
                    plan.fields(),
                    plan.filters(),
                    plan.order(),
                    cursor,
                    plan.limit(),
                    plan.metrics(),
                    false);
        } catch (Exception e) {
            throw new Problem(400, "CURSOR_INVALID");
        }
    }
}
