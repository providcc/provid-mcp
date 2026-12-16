package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Instant;
import java.util.*;

public final class Auth {
    private final StateStore store;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);

    public record Identity(
            String digest,
            String user,
            boolean admin,
            boolean sql,
            long version,
            String subject,
            long expires) {}

    public Auth(StateStore store, String initialPassword) {
        this.store = store;
        if (store.read(s -> s.users.isEmpty())) create("system", "admin", initialPassword, true);
    }

    public static long now() {
        return Instant.now().getEpochSecond();
    }

    public String hash(String password) {
        require(
                password != null
                        && password.length() >= 12
                        && password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72,
                "PASSWORD_LENGTH_12_TO_72_BYTES");
        return bcrypt.encode(password);
    }

    public void create(String actor, String name, String password, boolean admin) {
        id(name);
        var user = new User(hash(password), admin, true, 1);
        store.write(
                s -> {
                    if (s.users.putIfAbsent(name, user) != null)
                        throw new Problem(409, "USER_EXISTS");
                    s.change(actor, "create:" + name);
                    return null;
                });
    }

    public String login(String name, String password) {
        User u = store.read(s -> s.users.get(name));
        if (u == null
                || !u.enabled()
                || !store.read(s -> s.directoryAvailable(name, now()))
                || password == null
                || !bcrypt.matches(password, u.passwordHash()))
            throw new Problem(401, "INVALID_LOGIN");
        return store.write(
                s -> {
                    allowed(u.equals(s.users.get(name)));
                    s.change(name, "login");
                    return issue(s, new Token(name, "session", false, now() + 28800, "", "web"));
                });
    }

    public static String issue(State s, Token token) {
        String raw = Secrets.random();
        s.tokens.put(Secrets.digest(raw), token);
        return raw;
    }

    public static Identity check(State s, String hash, boolean web) {
        Token t = s.tokens.get(hash);
        if (t == null
                || t.expires() <= now()
                || !(web ? t.type().equals("session") : Set.of("api", "access").contains(t.type())))
            throw new Problem(401, "UNAUTHORIZED");
        User u = s.users.get(t.user());
        if (u == null || !u.enabled() || !s.directoryAvailable(t.user(), now()))
            throw new Problem(401, "UNAUTHORIZED");
        return new Identity(hash, t.user(), u.admin(), t.sql(), u.version(), null, t.expires());
    }

    public Identity authenticate(String header, boolean web) {
        if (header == null || !header.startsWith("Bearer ")) throw new Problem(401, "UNAUTHORIZED");
        return store.read(s -> check(s, Secrets.digest(header.substring(7)), web));
    }

    public String rotate(Identity actor, boolean sql) {
        return store.write(
                s -> {
                    check(s, actor.digest(), true);
                    s.tokens
                            .values()
                            .removeIf(t -> t.user().equals(actor.user()) && t.type().equals("api"));
                    s.change(actor.user(), "key.rotate");
                    return issue(
                            s,
                            new Token(
                                    actor.user(), "api", sql, now() + 90 * 86400, "", "personal"));
                });
    }

    public void password(Identity actor, String old, String next) {
        User u = store.read(s -> s.users.get(actor.user()));
        require(old != null && bcrypt.matches(old, u.passwordHash()), "INVALID_LOGIN");
        String hash = hash(next);
        store.write(
                s -> {
                    check(s, actor.digest(), true);
                    allowed(s.users.get(actor.user()).equals(u));
                    s.users.put(actor.user(), new User(hash, u.admin(), true, u.version() + 1));
                    s.tokens.values().removeIf(t -> t.user().equals(actor.user()));
                    s.codes.values().removeIf(c -> c.user().equals(actor.user()));
                    s.change(actor.user(), "password.change");
                    return null;
                });
    }

    public static void deactivate(State s, CatalogWrite cat, String name) {
        deactivate(s, name);
        cat.removeGrantsByUser(name);
    }

    public static void deactivate(State s, String name) {
        var user = s.users.get(name);
        require(user != null, "UNKNOWN_USER");
        s.users.put(name, new User(user.passwordHash(), user.admin(), false, user.version() + 1));
        s.subjects.values().removeIf(name::equals);
        s.tokens.values().removeIf(t -> t.user().equals(name));
        s.codes.values().removeIf(c -> c.user().equals(name));
        s.bindings.keySet().removeIf(k -> k.startsWith(name + "/"));
    }

    public void disable(Identity actor, String name) {
        store.writeCatalog(
                (s, cat) -> {
                    allowed(check(s, actor.digest(), true).admin() && !name.equals(actor.user()));
                    deactivate(s, cat, name);
                    s.change(actor.user(), "disable:" + name);
                    return null;
                });
    }
}
