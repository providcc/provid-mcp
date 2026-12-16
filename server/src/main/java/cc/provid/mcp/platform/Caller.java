package cc.provid.mcp.platform;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Effective MCP caller after intersecting subject policy, personal key policy and OAuth scope.
 * Flow rights and import template rights are already scoped to this key/token.
 */
public record Caller(
        String keyId,
        String subject,
        Set<String> scopes,
        Map<String, Set<String>> flowRights,
        Map<String, Set<String>> templateRights) {

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }

    public Set<String> flows() {
        return flowRights.keySet();
    }

    public Set<String> templates() {
        Set<String> out = new LinkedHashSet<>();
        templateRights.forEach((id, rights) -> {
            if (rights.contains("preview") || rights.contains("commit")) out.add(id);
        });
        return out;
    }

    public Set<String> rights() {
        Set<String> out = new LinkedHashSet<>();
        boolean read = hasScope("mcp:read");
        boolean write = hasScope("mcp:write");
        if (read) {
            flowRights.forEach((id, rights) -> {
                if (rights.contains("preview") || rights.contains("execute")) {
                    out.add("discover");
                    out.add("preview");
                    out.add("status");
                }
                if (rights.contains("execute") && !write) out.remove("execute");
            });
        }
        if (write) {
            flowRights.forEach((id, rights) -> {
                if (rights.contains("execute")) {
                    out.add("discover");
                    out.add("status");
                    out.add("execute");
                }
            });
        }
        if (read && templateRights.values().stream().anyMatch(r -> r.contains("preview")))
            out.add("import_preview");
        if (write && templateRights.values().stream().anyMatch(r -> r.contains("commit")))
            out.add("import_commit");
        return out;
    }

    public boolean can(String flow, String permission) {
        if (flow == null) return false;
        Set<String> rights = flowRights.get(flow);
        if (rights == null || !rights.contains(permission)) return false;
        return "execute".equals(permission) ? hasScope("mcp:write") : hasScope("mcp:read");
    }

    public void require(String flow, String permission) {
        if (!can(flow, permission)) throw new Problem(403, "ACTION_DENIED");
    }

    public boolean canImport(String templateId, String right) {
        if (templateId == null) return false;
        Set<String> rights = templateRights.get(templateId);
        if (rights == null || !rights.contains(right)) return false;
        return "commit".equals(right) ? hasScope("mcp:write") : hasScope("mcp:read");
    }

    public void requireImport(String templateId, String right) {
        if (!canImport(templateId, right))
            throw new Problem(403, "IMPORT_DENIED", "未授权此导入操作");
    }

    public boolean canAnyImport(String right) {
        return ("commit".equals(right) ? hasScope("mcp:write") : hasScope("mcp:read"))
                && templateRights.values().stream().anyMatch(r -> r.contains(right));
    }
}
