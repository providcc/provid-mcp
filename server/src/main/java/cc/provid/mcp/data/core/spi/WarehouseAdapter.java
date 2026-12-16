package cc.provid.mcp.data.core.spi;

import cc.provid.mcp.data.core.Access;
import cc.provid.mcp.data.core.QueryPlan;
import cc.provid.mcp.data.core.StateStore;

import java.util.*;

public interface WarehouseAdapter {
    record Page(List<Map<String, Object>> rows, String batch) {}

    Page execute(Access access, QueryPlan plan);

    Map<String, Object> inspect(StateStore.Source src, String login, String password);

    default Map<String, Object> lineage(
            StateStore.Source src, String login, String password, String db) {
        return Map.of();
    }

    void verify(Access access);

    Map<String, Integer> stats();

    void cancel(String user);

    void invalidate(String service, String principal);

    default String isolationMode(Access access) {
        return "native_rls";
    }
}
