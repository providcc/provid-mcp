package cc.provid.mcp.data.application;

import cc.provid.mcp.data.core.Auth;
import cc.provid.mcp.data.core.StateStore;
import cc.provid.mcp.platform.Problem;
import org.springframework.stereotype.Service;

/** Bridges unified platform callers to the data-domain access identity. */
@Service
public class DataActors {
    private final StateStore store;

    public DataActors(StateStore store) {
        this.store = store;
    }

    public Auth.Identity caller(String subject, boolean sql) {
        return store.read(s -> {
            var user = s.users.get(subject);
            if (user == null || !user.enabled() || !s.directoryAvailable(subject, Auth.now()))
                throw new Problem(403, "DATASET_UNAVAILABLE", "业务主体未启用或已被通讯录暂停");
            return new Auth.Identity("platform", subject, false, sql, user.version(), null,
                    Auth.now() + 900);
        });
    }

    public Auth.Identity admin(String username) {
        long version = store.read(s -> {
            var user = s.users.get(username);
            return user == null ? 1L : user.version();
        });
        return new Auth.Identity("platform-admin", username, true, true, version, null, Auth.now() + 900);
    }
}
