package cc.provid.mcp.action.application;

import com.fasterxml.jackson.databind.JsonNode;

/** Resolves the currently published immutable version of a sub-process target. */
public interface SubflowResolver {
    record Resolved(String flowId, String name, String revision, JsonNode dsl, String riskTier) {}

    Resolved resolve(String flowId);
}
