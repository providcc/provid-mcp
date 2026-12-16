package cc.provid.mcp.action.application;

import cc.provid.mcp.data.application.DataActors;
import cc.provid.mcp.data.application.Queries;
import cc.provid.mcp.platform.Problem;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Executes data_query flow nodes through Queries.run_select under the execution subject. */
@Service
public class DataQueryService implements DataQueryGateway {
    private final Queries queries;
    private final DataActors actors;

    public DataQueryService(Queries queries, DataActors actors) {
        this.queries = queries;
        this.actors = actors;
    }

    @Override
    public Map<String, Object> query(String subject, String serviceId, String db, String sql) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("serviceId", serviceId);
        if (db != null && !db.isBlank()) args.put("db", db);
        args.put("sql", sql);
        var actor = actors.caller(subject, true);
        Map<String, Object> result = queries.call(actor, "run_select", args, () -> true);
        if (result.containsKey("error")) {
            throw new Problem(403, String.valueOf(result.get("error")),
                    "受控数据查询失败: " + result.get("error"));
        }
        return result;
    }
}
