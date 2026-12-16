package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

public record Access(
        Auth.Identity actor,
        Source source,
        String principalId,
        Principal principal,
        Release release,
        String catalogVersion,
        String binding) {
    public Access(
            Auth.Identity actor, Source source, String id, Principal p, Release release) {
        this(
                actor,
                source,
                id,
                p,
                release,
                Secrets.digest(release.dataset() + ":" + release.version()),
                actor.user() + "/" + p.service());
    }

    public static Access resolve(
            State s, CatalogRead cat, Auth.Identity actor, String service, String dataset) {
        allowed(s.directoryAvailable(actor.user(), Auth.now()));
        User u = s.users.get(actor.user());
        allowed(
                u != null
                        && u.enabled()
                        && u.version() == actor.version()
                        && actor.expires() > Auth.now());
        if (actor.subject() != null)
            allowed(actor.user().equals(s.subjects.get(actor.subject())));
        if (service == null) {
            var names =
                    s.sources.keySet().stream()
                            .filter(k -> s.bindings.containsKey(actor.user() + "/" + k))
                            .toList();
            require(!names.isEmpty(), "NO_DATA_SOURCE");
            require(names.size() == 1, "SERVICE_REQUIRED");
            service = names.getFirst();
        }
        String binding = actor.user() + "/" + service;
        String pid = s.bindings.get(binding);
        allowed(pid != null && !s.changes.containsKey(pid));
        Principal p = s.principals.get(pid);
        Source source = s.sources.get(service);
        allowed(source != null && p != null && service.equals(p.service()));
        allowed(cat.countGrants(binding) > 0);
        Release chosen;
        if (dataset == null) {
            var firstPage = cat.searchGrantedCatalog(binding, service, "", 1, 1);
            allowed(!firstPage.items().isEmpty());
            chosen = p.visible(firstPage.items().getFirst());
        } else if (dataset.contains(".")) {
            allowed(cat.hasGrant(binding, dataset));
            var rel = cat.getRelease(service, dataset).orElse(null);
            allowed(rel != null && rel.published());
            chosen = p.visible(rel);
        } else {
            var matches = cat.getGrants(binding).stream()
                    .filter(id -> id.endsWith("." + dataset))
                    .flatMap(id -> cat.getRelease(p.service(), id).stream())
                    .filter(Release::published).limit(2).toList();
            allowed(matches.size() == 1);
            chosen = p.visible(matches.getFirst());
        }
        return new Access(
                actor, source, pid, p, chosen, cat.grantsDigest(binding, service), binding);
    }

    public void recheck(State s, CatalogRead cat) {
        var current = resolve(s, cat, actor, release.service(), release.dataset());
        allowed(
                principal.equals(current.principal())
                        && principalId.equals(current.principalId())
                        && source.equals(current.source()));
        require(catalogVersion.equals(current.catalogVersion()), "RELEASE_CHANGED");
    }
}
