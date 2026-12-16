package cc.provid.mcp.data.application;

import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.ManagedPolicyGateway;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

// A deployment may explicitly delegate one existing, named PostgreSQL policy.
// The management credential never enters the query connection pool.
@Service
public final class ManagedAccess {
    private final String target;
    private final String manager;
    private final String password;
    private final StateStore store;
    private final WarehouseAdapter warehouse;
    private final ManagedPolicyGateway gateway;

    public ManagedAccess(
            StateStore store,
            WarehouseAdapter warehouse,
            ManagedPolicyGateway gateway,
            @Value("${provid-mcp.data.managed-target:}") String target,
            @Value("${provid-mcp.data.manager:}") String manager,
            @Value("${provid-mcp.data.manager-password:}") String password) {
        this.store = store;
        this.warehouse = warehouse;
        this.gateway = gateway;
        this.target = target;
        this.manager = manager;
        this.password = password;
    }

    public boolean enabled() {
        return !target.isBlank() && !manager.isBlank() && !password.isBlank();
    }

    public record Preview(
            String id,
            String from,
            String to,
            long version,
            List<String> users,
            List<String> columns,
            List<String> grant,
            List<String> revoke,
            String fingerprint) {}

    private Access resolve(State s, CatalogRead cat, Auth.Identity actor, String pid) {
        allowed(actor.admin());
        var p = s.principals.get(pid);
        require(
                p != null
                        && !manager.isEmpty()
                        && !manager.equals(p.login())
                        && !password.isBlank(),
                "NOT_MANAGED");
        var parts = target.split("/", -1);
        require(parts.length == 5, "NOT_MANAGED");
        var r = cat.getRelease(p.service(), parts[2] + "." + parts[3]).orElse(null);
        var source = s.sources.get(p.service());
        require(
                r != null
                        && r.published()
                        && source != null
                        && source.kind().equals("postgres"),
                "NOT_MANAGED");
        String path =
                source.host()
                        + ":"
                        + source.port()
                        + "/"
                        + source.database()
                        + "/"
                        + r.namespace()
                        + "/"
                        + r.table()
                        + "/"
                        + p.login();
        require(target.equals(path) && p.login().length() <= 54, "NOT_MANAGED");
        require(
                s.principals.values().stream().filter(x -> x.login().equals(p.login())).count()
                        == 1,
                "DUPLICATE_SUBJECT");
        return new Access(actor, source, pid, p, r);
    }

    private Preview describe(State s, CatalogRead cat, Access a, String region, List<String> desired) {
        var current = a.principal().visible(a.release()).columns();
        var columns = desired == null ? current : List.copyOf(desired);
        String scopeCol = a.release().effectiveScopeColumn();
        require(
                scopeCol != null
                        && columns.contains(scopeCol)
                        && a.release().columns().containsAll(columns)
                        && columns.stream().distinct().count() == columns.size(),
                "INVALID_COLUMNS");
        if (!a.principal().region().equals(region))
            require(
                    s.bindings.entrySet().stream()
                            .filter(e -> e.getValue().equals(a.principalId()))
                            .allMatch(
                                    e ->
                                            cat.getGrants(e.getKey())
                                                    .equals(List.of(a.release().dataset()))),
                    "OTHER_BINDINGS");
        var scope = a.principal().scopes().get(a.release().dataset());
        if (scope != null && scope.metrics() != null) {
            var p = a.principal();
            new Principal(
                            p.service(),
                            p.login(),
                            p.password(),
                            region,
                            p.detail(),
                            p.version(),
                            Map.of(a.release().dataset(), scope.restrict(columns)),
                            p.compat())
                    .visible(a.release());
        }
        var grants = columns.stream().filter(x -> !current.contains(x)).toList();
        var revokes = current.stream().filter(x -> !columns.contains(x)).toList();
        var p = a.principal();
        var users =
                s.bindings.entrySet().stream()
                        .filter(e -> e.getValue().equals(a.principalId()))
                        .map(e -> e.getKey().split("/")[0])
                        .sorted()
                        .toList();
        String hash =
                Secrets.digest(
                        target
                                + "|"
                                + a.release()
                                + "|"
                                + p.version()
                                + "|"
                                + region
                                + "|"
                                + users
                                + "|"
                                + columns);
        return new Preview(
                a.principalId(),
                p.region(),
                id(region),
                p.version(),
                users,
                columns,
                grants,
                revokes,
                hash);
    }

    public Preview preview(Auth.Identity actor, String pid, String region, List<String> columns) {
        var a = store.readCatalog((s, cat) -> resolve(s, cat, actor, pid));
        var plan = store.readCatalog((s, cat) -> describe(s, cat, a, region, columns));
        gateway.inspectOrApply(
                a, plan.to(), plan.columns(), plan.grant(), plan.revoke(), false, manager,
                password);
        return plan;
    }

    public synchronized void apply(
            Auth.Identity actor,
            String pid,
            String region,
            String fingerprint,
            List<String> columns) {
        id(region);
        var a =
                store.writeCatalog(
                        (s, cat) -> {
                            var current = resolve(s, cat, actor, pid);
                            var plan = describe(s, cat, current, region, columns);
                            Change pending = s.changes.get(pid);
                            if (pending == null) {
                                require(plan.fingerprint().equals(fingerprint), "PREVIEW_CHANGED");
                                s.changes.put(
                                        pid,
                                        new Change(
                                                UUID.randomUUID().toString(),
                                                region,
                                                fingerprint,
                                                plan.columns(),
                                                current.principal().version()));
                                s.change(actor.user(), "pause:" + pid);
                            } else
                                require(
                                        pending.region().equals(region)
                                                && pending.fingerprint().equals(fingerprint)
                                                && pending.version()
                                                        == current.principal().version()
                                                && pending.columns().equals(plan.columns()),
                                        "CHANGE_IN_PROGRESS");
                            return current;
                        });
        var pending = store.read(s -> s.changes.get(pid));
        var plan = store.readCatalog((s, cat) -> describe(s, cat, a, region, pending.columns()));
        plan.users().forEach(warehouse::cancel);
        var p = a.principal();
        warehouse.invalidate(p.service(), pid);
        gateway.inspectOrApply(
                a, plan.to(), plan.columns(), plan.grant(), plan.revoke(), true, manager,
                password);
        var scopes = new TreeMap<>(p.scopes());
        var oldScope = scopes.get(a.release().dataset());
        scopes.put(
                a.release().dataset(),
                oldScope == null ? new Scope(plan.columns(), null) : oldScope.restrict(plan.columns()));
        var next =
                new Principal(
                        p.service(),
                        p.login(),
                        p.password(),
                        region,
                        p.detail(),
                        p.version() + 1,
                        scopes,
                        p.compat());
        warehouse.verify(new Access(actor, a.source(), pid, next, next.visible(a.release())));
        store.writeCatalog(
                (s, cat) -> {
                    require(
                            pending.equals(s.changes.get(pid))
                                    && a.equals(resolve(s, cat, actor, pid)),
                            "CHANGE_CONFLICT");
                    s.principals.put(pid, next);
                    s.changes.remove(pid);
                    s.change(actor.user(), "policy:" + pid + ":" + pending.id());
                    return null;
                });
    }
}
