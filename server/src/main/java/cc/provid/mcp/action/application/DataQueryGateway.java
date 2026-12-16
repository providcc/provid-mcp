package cc.provid.mcp.action.application;

import java.util.Map;

/** Controlled read access through the unified data-domain authorization path. */
public interface DataQueryGateway {
    Map<String, Object> query(String subject, String serviceId, String db, String sql);
}
