package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.*;
import static cc.provid.mcp.data.core.StateStore.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.*;

// Only typed, validated fields reach the renderer. Caller SQL is never forwarded.
public record QueryPlan(
        List<String> fields,
        List<Filter> filters,
        List<Sort> order,
        Cursor after,
        int limit,
        List<Metric> metrics,
        boolean explicitLimit) {
    public record Sort(String column, boolean desc) {}

    public record Filter(String column, String op, List<?> values) {}

    public record Bound(String sql, List<Object> values) {}

    public record SqlSyntax(String quote, boolean nullsOrderingClause) {
        public static final SqlSyntax POSTGRES = new SqlSyntax("\"", true);
        public static final SqlSyntax DORIS = new SqlSyntax("\u0060", true);
        public static final SqlSyntax MYSQL = new SqlSyntax("\u0060", false);
    }

    private static final Map<String, String> OPS =
            Map.of(
                    "eq", "=", "neq", "<>", "in", "IN", "gt", ">", "gte", ">=", "lt", "<", "lte",
                    "<=", "between", "BETWEEN");

    public static QueryPlan metrics(Access a, Map<String, Object> args) {
        var r = a.release();
        var p = a.principal();
        boolean sql = a.actor().sql();
        allowed(p.allowedFields(r, sql, true).containsAll((List<?>) args.getOrDefault("dimensions", List.of())));
        var filters = p.allowedFields(r, sql, false);
        for (Object raw : (List<?>) args.getOrDefault("filters", List.of()))
            allowed(raw instanceof Map<?, ?> f && filters.contains(f.get("column")));
        return metrics(r, args);
    }

    public static QueryPlan metrics(Release r, Map<String, Object> args) {
        var ids = (List<?>) args.get("metric_ids");
        var metrics = r.metrics().stream().filter(m -> ids.contains(m.id())).toList();
        allowed(!ids.isEmpty() && metrics.size() == ids.size());
        var first = metrics.getFirst();
        require(
                metrics.stream()
                        .allMatch(
                                m ->
                                        Objects.equals(m.dateField(), first.dateField())
                                                && m.grain().equals(first.grain())
                                                && m.timeZone().equals(first.timeZone())
                                                && m.snapshot() == first.snapshot()
                                                && (!m.snapshot()
                                                        || m.function().equals(first.function()))),
                "INCOMPATIBLE_GRAIN");
        var columns = (List<?>) args.getOrDefault("dimensions", List.of());
        allowed(r.columns().containsAll(columns));
        var filters = new ArrayList<Filter>();
        for (Object raw : (List<?>) args.getOrDefault("filters", List.of())) {
            if (!(raw instanceof Map<?, ?> f) || !(f.get("values") instanceof List<?> vs))
                throw new Problem(400, "INVALID_FILTER");
            String op = Objects.toString(f.get("op"), "eq");
            String col = Objects.toString(f.get("column"), "");
            allowed(r.columns().contains(col));
            require(
                    Set.of("column", "op", "values").containsAll(f.keySet())
                            && OPS.containsKey(op)
                            && (op.equals("in")
                                    ? !vs.isEmpty() && vs.size() <= 100
                                    : vs.size() == (op.equals("between") ? 2 : 1))
                            && vs.stream()
                                    .allMatch(v -> v instanceof String || v instanceof Number),
                    "INVALID_FILTER");
            filters.add(new Filter(col, op, vs));
        }
        for (Metric metric : metrics) {
            for (String dim : metric.requiredDimensions()) {
                require(
                        columns.contains(dim)
                                || filters.stream()
                                        .anyMatch(
                                                f ->
                                                        f.column().equals(dim)
                                                                && Set.of("eq", "in")
                                                                        .contains(f.op())
                                                                && f.values().size() == 1),
                        "DIMENSION_REQUIRED");
            }
        }
        first.window(args.get("period"), filters);
        return new QueryPlan(
                columns.stream().map(Object::toString).distinct().toList(),
                filters,
                columns.stream()
                        .map(Object::toString)
                        .distinct()
                        .map(c -> new Sort(c, false))
                        .toList(),
                null,
                (int) args.getOrDefault("limit", 100),
                metrics,
                false);
    }

    public static String target(String sql, String db) {
        var p = new Parser(sql);
        p.expect("select");
        do {
            id(p.next());
        } while (p.take(","));
        p.expect("from");
        String name = id(p.next());
        if (p.take(".")) return name + "." + id(p.next());
        return db == null ? name : id(db) + "." + name;
    }

    public static QueryPlan detail(Release r, Map<String, Object> args) {
        var p = new Parser((String) args.get("sql"));
        p.expect("select");
        var fields = new ArrayList<String>();
        do {
            fields.add(p.column(r));
        } while (p.take(","));
        p.expect("from");
        String table = p.next();
        if (p.take(".")) {
            allowed(table.equals(r.namespace()));
            table = p.next();
        }
        allowed(
                table.equals(r.table())
                        && r.namespace().equals(args.getOrDefault("db", r.namespace())));
        var filters = new ArrayList<Filter>();
        if (p.take("where"))
            do {
                String column = p.column(r);
                String symbol = p.next();
                String op =
                        OPS.entrySet().stream()
                                .filter(e -> e.getValue().equalsIgnoreCase(symbol))
                                .map(Map.Entry::getKey)
                                .findFirst()
                                .orElseThrow(Parser::invalid);
                var values = new ArrayList<Object>();
                if (op.equals("in")) {
                    p.expect("(");
                    do {
                        values.add(p.literal());
                    } while (p.take(","));
                    p.expect(")");
                } else {
                    values.add(p.literal());
                    if (op.equals("between")) {
                        p.expect("and");
                        values.add(p.literal());
                    }
                }
                filters.add(new Filter(column, op, values));
            } while (p.take("and"));
        var order = new ArrayList<Sort>();
        require(fields.stream().distinct().count() == fields.size(), "DUPLICATE_FIELD");
        if (p.take("order")) {
            p.expect("by");
            do {
                String col = p.column(r);
                require(
                        order.size() < 8 && order.stream().noneMatch(k -> k.column().equals(col)),
                        "INVALID_ORDER");
                boolean desc = p.take("desc");
                if (!desc) p.take("asc");
                order.add(new Sort(col, desc));
            } while (p.take(","));
        }
        int limit = (int) args.getOrDefault("page_size", 100);
        boolean explicit = p.take("limit");
        if (explicit) {
            String token = p.next();
            if (!token.matches("[1-9][0-9]{0,3}")) throw Parser.invalid();
            limit = Math.min(limit, Integer.parseInt(token));
        }
        if (p.cursor != p.tokens.size()) throw Parser.invalid();
        return new QueryPlan(fields, filters, order, null, limit, List.of(), explicit);
    }

    public Bound compile(Release r, Principal principal, boolean postgres) {
        return compile(r, principal, postgres ? SqlSyntax.POSTGRES : SqlSyntax.DORIS);
    }

    public Bound compile(Release r, Principal principal, SqlSyntax syntax) {
        String quote = syntax.quote();
        java.util.function.Function<String, String> q = x -> quote + id(x) + quote;
        var select = new ArrayList<>(fields.stream().map(q).toList());
        String group = String.join(",", select);
        for (var metric : metrics) select.add(metric.expression(q) + " AS " + q.apply(metric.id()));
        var sql = new StringBuilder("SELECT ").append(String.join(",", select)).append(" FROM ");
        boolean snapshot = !metrics.isEmpty() && metrics.getFirst().snapshot();
        if (snapshot) {
            var first = metrics.getFirst();
            var inputs = new LinkedHashSet<>(fields);
            metrics.forEach(m -> inputs.add(m.field()));
            sql.append("(SELECT ")
                    .append(String.join(",", inputs.stream().map(q).toList()))
                    .append(", DENSE_RANK() OVER (");
            if (first.function().equals("last_by_group") && !group.isEmpty())
                sql.append("PARTITION BY ").append(group);
            sql.append(" ORDER BY ")
                    .append(q.apply(first.dateField()))
                    .append(syntax.nullsOrderingClause() ? " DESC NULLS LAST" : " DESC")
                    .append(") AS __dm_rank FROM ");
        }
        principal.checkRegion(r);
        String scopeCol = r.effectiveScopeColumn();
        boolean scoped = scopeCol != null && !"*".equals(principal.region());
        sql.append(q.apply(r.namespace())).append(".").append(q.apply(r.table()));
        var params = new ArrayList<Object>();
        if (scoped) {
            sql.append(" WHERE ").append(q.apply(scopeCol)).append(" = ?");
            params.add(principal.region());
        } else if (!filters.isEmpty() || after != null) {
            sql.append(" WHERE 1=1");
        }
        for (Filter f : filters) {
            sql.append(" AND ")
                    .append(q.apply(f.column()))
                    .append(" ")
                    .append(OPS.get(f.op()))
                    .append(" ");
            sql.append(
                    switch (f.op()) {
                        case "between" -> "? AND ?";
                        case "in" ->
                                "("
                                        + String.join(
                                                ",", Collections.nCopies(f.values().size(), "?"))
                                        + ")";
                        default -> "?";
                    });
            params.addAll(f.values());
        }
        if (after != null) {
            // Lexicographic seek using the exact direction and null placement of ORDER BY.
            var alternatives = new ArrayList<String>();
            for (int i = 0; i < order.size(); i++) {
                var terms = new ArrayList<String>();
                for (int k = 0; k <= i; k++) {
                    var sort = order.get(k);
                    String col = q.apply(sort.column());
                    String value = after.last().get(k);
                    if (k < i) terms.add(col + (value == null ? " IS NULL" : " = ?"));
                    else if (value == null) terms.add(sort.desc() ? "FALSE" : col + " IS NOT NULL");
                    else
                        terms.add(
                                sort.desc()
                                        ? "(" + col + " < ? OR " + col + " IS NULL)"
                                        : col + " > ?");
                    if (value != null) params.add(value);
                }
                alternatives.add("(" + String.join(" AND ", terms) + ")");
            }
            sql.append(" AND (").append(String.join(" OR ", alternatives)).append(")");
        }
        if (snapshot) sql.append(") AS snapshots WHERE __dm_rank=1");
        if (!metrics.isEmpty() && !group.isEmpty()) sql.append(" GROUP BY ").append(group);
        if (!order.isEmpty())
            sql.append(" ORDER BY ")
                    .append(
                            String.join(
                                    ",",
                                    order.stream()
                                            .map(
                                                    k ->
                                                            q.apply(k.column())
                                                                    + (k.desc()
                                                                            ? (syntax
                                                                                            .nullsOrderingClause()
                                                                                    ? " DESC NULLS"
                                                                                          + " LAST"
                                                                                    : " DESC")
                                                                            : (syntax
                                                                                            .nullsOrderingClause()
                                                                                    ? " ASC NULLS"
                                                                                          + " FIRST"
                                                                                    : " ASC")))
                                            .toList()));
        sql.append(" LIMIT ").append(limit + 1);
        return new Bound(sql.toString(), params);
    }

    private static final class Parser {
        static final Pattern TOKEN =
                Pattern.compile(
                        "\\s+|[A-Za-z_][A-Za-z_0-9]*|-?[0-9]+(?:\\.[0-9]+)?|'(?:[^']++|'')*'|<=|>=|<>|[=<>.,()]");
        final List<String> tokens = new ArrayList<>();
        int cursor;

        Parser(String sql) {
            var matcher = TOKEN.matcher(sql);
            for (int i = 0; i < sql.length(); ) {
                matcher.region(i, sql.length());
                if (!matcher.lookingAt()) throw invalid();
                if (!matcher.group().isBlank()) tokens.add(matcher.group());
                i = matcher.end();
            }
        }

        static Problem invalid() {
            return new Problem(400, "UNSUPPORTED_SELECT");
        }

        boolean take(String token) {
            if (cursor == tokens.size() || !tokens.get(cursor).equalsIgnoreCase(token))
                return false;
            cursor++;
            return true;
        }

        void expect(String token) {
            if (!take(token)) throw invalid();
        }

        String next() {
            if (cursor == tokens.size()) throw invalid();
            return tokens.get(cursor++);
        }

        String column(Release r) {
            String name = next();
            allowed(r.columns().contains(name));
            return name;
        }

        Object literal() {
            String token = next();
            if (token.startsWith("'"))
                return token.substring(1, token.length() - 1).replace("''", "'");
            try {
                return new BigDecimal(token);
            } catch (NumberFormatException ex) {
                throw invalid();
            }
        }
    }
}
