package cc.provid.mcp.data.application;

import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.data.core.spi.DirectoryProvider;
import cc.provid.mcp.data.core.spi.WarehouseAdapter;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public final class Directories {
    private final StateStore store;
    private final WarehouseAdapter warehouse;
    private final DirectoryProvider provider;
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    public Directories(
            StateStore store, WarehouseAdapter warehouse, DirectoryProvider provider) {
        this.store = store;
        this.warehouse = warehouse;
        this.provider = provider;
    }

    public void configure(String actor, String key, DirectorySource next) {
        id(key);
        require(
                next != null
                        && Set.of("wecom", "feishu", "dingtalk").contains(next.vendor())
                        && next.organization() != null
                        && !next.organization().isBlank()
                        && next.app() != null
                        && !next.app().isBlank()
                        && next.secret() != null
                        && !next.secret().isBlank()
                        && next.root() != null
                        && !next.root().isBlank()
                        && (!Set.of("wecom", "dingtalk").contains(next.vendor())
                                || next.root().matches("[0-9]+")),
                "INVALID_DIRECTORY");
        store.write(
                s -> {
                    var old = s.directories.get(key);
                    require(
                            (old == null ? 0 : old.version()) == next.version(),
                            "VERSION_CONFLICT");
                    if (old != null)
                        require(
                                old.organization().equals(next.organization())
                                        && old.vendor().equals(next.vendor())
                                        && old.app().equals(next.app())
                                        && old.root().equals(next.root()),
                                "NEW_SOURCE_REQUIRED");
                    s.directories.put(
                            key,
                            new DirectorySource(
                                    next.vendor(),
                                    next.organization(),
                                    next.app(),
                                    next.secret(),
                                    next.root(),
                                    next.version() + 1));
                    s.change(actor, "directory.configure:" + key);
                    return null;
                });
    }

    public static boolean available(StateStore.State s, String user) {
        return s.directoryAvailable(user, Auth.now());
    }

    public void link(String actor, DirectoryLink input) {
        store.write(
                s -> {
                    var user = s.users.get(input.user());
                    var snapshot = s.snapshots.get(input.source());
                    var dir = s.directories.get(input.source());
                    require(
                            user != null
                                    && user.enabled()
                                    && !user.admin()
                                    && dir != null
                                    && snapshot != null
                                    && snapshot.time() + 86400 > Auth.now()
                                    && snapshot.version() == dir.version(),
                            "INVALID_LINK");
                    var person = snapshot.people().get(input.externalId());
                    require(
                            person != null && person.status() == DirectoryStatus.ACTIVE,
                            "INACTIVE_MEMBER");
                    String key = input.source() + "/" + input.externalId();
                    var existing = s.links.get(key);
                    if (existing != null)
                        require(
                                !(existing.review() && existing.primary())
                                        && existing.user().equals(input.user())
                                        && existing.primary() == input.primary(),
                                "LINK_CONFLICT");
                    if (input.primary())
                        require(
                                s.links.entrySet().stream()
                                        .noneMatch(
                                                e ->
                                                        !e.getKey().equals(key)
                                                                && e.getValue().primary()
                                                                && e.getValue()
                                                                        .user()
                                                                        .equals(input.user())),
                                "PRIMARY_EXISTS");
                    s.links.put(
                            key,
                            new DirectoryLink(
                                    input.source(),
                                    input.externalId(),
                                    input.user(),
                                    input.primary(),
                                    false));
                    s.change(actor, "directory.link:" + input.source() + ":" + input.user());
                    return null;
                });
    }

    public record ChangeEvent(
            String organization,
            long version,
            long sequence,
            String externalId,
            DirectoryStatus status) {}

    // Optional trusted relay. A sequence is unique within a source, across restarts and key
    // rotation.
    public void receive(String key, String authorization, ChangeEvent event) {
        String secret = System.getenv("PROVID_MCP_EVENTS_" + id(key));
        allowed(
                secret != null
                        && secret.length() >= 32
                        && authorization != null
                        && MessageDigest.isEqual(
                                ("Bearer " + secret).getBytes(StandardCharsets.UTF_8),
                                authorization.getBytes(StandardCharsets.UTF_8)));
        accept(key, event);
    }

    public void accept(String key, ChangeEvent event) {
        require(
                event.status() != null
                        && event.sequence() > 0
                        && event.externalId() != null
                        && !event.externalId().isBlank(),
                "INVALID_EVENT");
        String affected =
                store.write(
                        s -> {
                            var source = s.directories.get(key);
                            allowed(
                                    source != null
                                            && source.organization().equals(event.organization())
                                            && source.version() == event.version());
                            long last = s.eventSequence.getOrDefault(key, 0L);
                            if (event.sequence() <= last) return null;
                            if (event.sequence() != last + 1) throw new Problem(409, "EVENT_GAP");
                            String external =
                                    source.vendor().equals("wecom")
                                            ? event.externalId().toLowerCase(Locale.ROOT)
                                            : event.externalId();
                            s.eventSequence.put(key, event.sequence());
                            s.change(
                                    "relay",
                                    "directory.event:"
                                            + key
                                            + ":"
                                            + event.sequence()
                                            + ":"
                                            + event.status());
                            var snapshot = s.snapshots.get(key);
                            var link = s.links.get(key + "/" + external);
                            if (snapshot != null) {
                                var person = snapshot.people().get(external);
                                // A positive notification never activates an account without a
                                // fresh full snapshot.
                                if (person != null && event.status() != DirectoryStatus.ACTIVE)
                                    snapshot.people()
                                            .put(
                                                    external,
                                                    new DirectoryPerson(
                                                            external,
                                                            person.name(),
                                                            person.departments(),
                                                            event.status()));
                            }
                            if (link == null || event.status() == DirectoryStatus.ACTIVE)
                                return null;
                            s.links.put(
                                    key + "/" + external,
                                    new DirectoryLink(
                                            key, external, link.user(), link.primary(), true));
                            if (!link.primary()) return null;
                            suspend(s, link, event.status(), "relay");
                            return link.user();
                        });
        if (affected != null) warehouse.cancel(affected);
    }

    private static void suspend(
            StateStore.State s, DirectoryLink link, DirectoryStatus status, String actor) {
        if (status == DirectoryStatus.DISABLED && s.users.get(link.user()).enabled()) {
            Auth.deactivate(s, link.user());
            s.change(actor, "directory.disable:" + link.user());
        }
        s.alert("IDENTITY_SUSPENDED", link.source());
    }

    public void reinstate(Auth.Identity actor, DirectoryLink selected, String newHash) {
        String user = selected.user();
        store.write(
                s -> {
                    allowed(actor.admin());
                    var u = s.users.get(user);
                    var snap = s.snapshots.get(selected.source());
                    var source = s.directories.get(selected.source());
                    String key = selected.source() + "/" + selected.externalId();
                    var old = s.links.get(key);
                    require(
                            u != null
                                    && !u.admin()
                                    && snap != null
                                    && source != null
                                    && snap.version() == source.version()
                                    && snap.time() + 86400 > Auth.now()
                                    && !s.syncFailed.contains(selected.source()),
                            "FRESH_SNAPSHOT_REQUIRED");
                    var person = snap.people().get(selected.externalId());
                    require(
                            person != null
                                    && person.status() == DirectoryStatus.ACTIVE
                                    && old != null
                                    && old.user().equals(user),
                            "INVALID_LINK");
                    require(old.review() || !old.primary() || !u.enabled(), "NO_REVIEW_REQUIRED");
                    Auth.deactivate(s, user);
                    s.links
                            .entrySet()
                            .removeIf(
                                    e ->
                                            e.getValue().user().equals(user)
                                                    && e.getValue().primary());
                    s.links.put(
                            key,
                            new DirectoryLink(
                                    selected.source(), selected.externalId(), user, true, false));
                    s.users.put(user, new StateStore.User(newHash, false, true, u.version() + 1));
                    s.change(actor.user(), "directory.reinstate:" + user + ":" + selected.source());
                    return null;
                });
        warehouse.cancel(user);
    }

    public void sync(String actor, String key) {
        if (!running.add(key)) throw new Problem(409, "SYNC_IN_PROGRESS");
        try {
            DirectorySource source = store.read(s -> s.directories.get(key));
            require(source != null, "UNKNOWN_DIRECTORY");
            long checkpoint = store.read(s -> s.eventSequence.getOrDefault(key, 0L));
            DirectorySnapshot snapshot = provider.snapshot(source);
            var affected =
                    store.write(
                            s -> {
                                require(
                                        source.equals(s.directories.get(key))
                                                && source.version() == snapshot.version()
                                                && s.eventSequence.getOrDefault(key, 0L)
                                                        == checkpoint,
                                        "STALE_SNAPSHOT");
                                var users = new HashSet<String>();
                                var previous = s.snapshots.get(key);
                                if (previous != null
                                        && (!snapshot.units()
                                                        .keySet()
                                                        .containsAll(previous.units().keySet())
                                                || !snapshot.people()
                                                        .keySet()
                                                        .containsAll(previous.people().keySet())))
                                    s.alert("DIRECTORY_SCOPE_REDUCED", key);
                                for (var e : s.links.entrySet()) {
                                    var link = e.getValue();
                                    if (!key.equals(link.source())) continue;
                                    var person = snapshot.people().get(link.externalId());
                                    if (person != null
                                            && person.status() == DirectoryStatus.ACTIVE)
                                        continue;
                                    e.setValue(
                                            new DirectoryLink(
                                                    key,
                                                    link.externalId(),
                                                    link.user(),
                                                    link.primary(),
                                                    true));
                                    if (!link.primary()) continue;
                                    suspend(
                                            s,
                                            link,
                                            person == null
                                                    ? DirectoryStatus.REVIEW
                                                    : person.status(),
                                            actor);
                                    users.add(link.user());
                                }
                                s.snapshots.put(key, snapshot);
                                s.syncFailed.remove(key);
                                s.change(actor, "directory.sync:" + key);
                                return users;
                            });
            affected.forEach(warehouse::cancel);
        } catch (Exception e) {
            store.write(
                    s -> {
                        if (s.directories.containsKey(key)) {
                            s.syncFailed.add(key);
                            s.change(actor, "directory.failed:" + key);
                        }
                        return null;
                    });
            throw new Problem(503, "DIRECTORY_SYNC_FAILED");
        } finally {
            running.remove(key);
        }
    }

    @Scheduled(fixedDelayString = "${provid-mcp.data.sync-ms:3600000}", initialDelay = 60000)
    public void syncAll() {
        for (String key : store.read(s -> List.copyOf(s.directories.keySet()))) {
            try {
                sync("scheduler", key);
            } catch (Problem ignored) {
                /* failure already recorded */
            }
        }
    }
}
