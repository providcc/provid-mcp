package cc.provid.mcp.data.application;

import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.core.StateStore;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
final class Maintenance {
    private final StateStore store;
    private final long retention;

    Maintenance(StateStore store, @Value("${provid-mcp.data.retention-days:90}") int days) {
        Problem.require(days >= 1, "INVALID_RETENTION");
        this.store = store;
        this.retention = Duration.ofDays(days).toMillis();
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 30000)
    void cleanup() {
        store.write(
                s -> {
                    long now = Auth.now();
                    s.codes.values().removeIf(c -> c.expires() <= now);
                    s.tokens.values().removeIf(t -> t.expires() <= now);
                    s.links.values().stream()
                            .filter(StateStore.DirectoryLink::primary)
                            .filter(link -> !s.directoryAvailable(link.user(), now))
                            .map(StateStore.DirectoryLink::source)
                            .distinct()
                            .forEach(source -> s.alert("IDENTITY_SUSPENDED", source));
                    return null;
                });
        store.prune(System.currentTimeMillis() - retention);
    }
}
