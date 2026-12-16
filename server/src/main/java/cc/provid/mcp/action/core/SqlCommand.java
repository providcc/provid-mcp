package cc.provid.mcp.action.core;

import cc.provid.mcp.platform.Problem;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

/** Only entire scalar value slots are dynamic. Old quoted whole slots remain compatible. */
public record SqlCommand(String sql, List<String> paths) {
    private static final Pattern SLOT = Pattern.compile("('?)\\{\\{\\s*((?:input|steps)(?:\\.[a-zA-Z0-9_-]+)+)\\s*}}\\1");

    public static SqlCommand compile(String template) {
        var paths = new ArrayList<String>();
        var sql = SLOT.matcher(template.strip()).replaceAll(m -> {
            paths.add(m.group(2));
            return "?";
        });
        if (!sql.matches("(?is)^(select|insert|update|delete)\\s+.+") || sql.contains("{{")
                || sql.contains("}}") || sql.contains(";") || sql.contains("--") || sql.contains("/*")
                || sql.chars().filter(c -> c=='?').count()!=paths.size())
            throw new Problem(422,"INVALID_SQL_TEMPLATE");
        return new SqlCommand(sql,List.copyOf(paths));
    }

    public void bind(PreparedStatement st, Map<String,Object> root) throws SQLException {
        for (int i=0;i<paths.size();i++) {
            Object value = ExprEvaluator.readPath(root, paths.get(i));
            if (value!=null && !(value instanceof Number || value instanceof String || value instanceof Boolean))
                throw new Problem(422,"INVALID_SQL_PARAMETER");
            st.setObject(i+1,value);
        }
    }
}
