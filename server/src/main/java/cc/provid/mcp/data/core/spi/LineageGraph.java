package cc.provid.mcp.data.core.spi;

import java.time.Instant;
import java.util.*;

/** Unified cross-warehouse lineage graph builder and SQL table-reference extractor. */
public final class LineageGraph {
    public static final int MAX_NODES = 50000;

    private static final Set<String> SCALAR_FROM_FUNCTIONS =
            Set.of("EXTRACT", "TRIM", "SUBSTRING", "OVERLAY", "POSITION");
    private static final Set<String> TABLE_CLAUSE_END =
            Set.of(
                    "WHERE", "GROUP", "HAVING", "WINDOW", "QUALIFY", "ORDER", "LIMIT", "OFFSET",
                    "FETCH", "UNION", "INTERSECT", "EXCEPT", "FOR", "LOCK", "INTO", "SET", "ON",
                    "USING", "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "NATURAL",
                    "STRAIGHT_JOIN", "APPLY", "VALUES", "SELECT", "WITH", "WHEN", "THEN", "ELSE",
                    "END");
    private static final Set<String> SKIP_TABLES =
            Set.of("DUAL", "LATERAL", "UNNEST", "JSON_TABLE", "TABLE", "VALUES", "GENERATE_SERIES");

    private final String kind;
    private final String database;
    private final Map<String, MutableNode> nodes = new LinkedHashMap<>();
    private final Set<EdgeKey> edges = new LinkedHashSet<>();
    private boolean truncated;

    private record EdgeKey(String from, String to, String relation) {}

    private static final class MutableNode {
        final String id;
        final String schema;
        final String table;
        String kind;
        String status;
        String refresh;
        String sync;

        MutableNode(String id, String schema, String table, String kind) {
            this.id = id;
            this.schema = schema;
            this.table = table;
            this.kind = kind;
        }

        void merge(String kind, String status, String refresh, String sync) {
            if (kind != null && (!"BASE_TABLE".equals(kind) || this.kind == null)) this.kind = kind;
            if (status != null && !status.isBlank()) this.status = status;
            if (refresh != null && !refresh.isBlank()) this.refresh = refresh;
            if (sync != null && !sync.isBlank()) this.sync = sync;
        }
    }

    public LineageGraph(String kind, String database) {
        this.kind = kind;
        this.database = database == null || database.isBlank() ? "*" : database;
    }

    public void markTruncated(boolean truncated) {
        this.truncated = this.truncated || truncated;
    }

    public boolean hasNode(String id) {
        return nodes.containsKey(id);
    }

    public void addNode(
            String id,
            String schema,
            String table,
            String nodeKind,
            String status,
            String refresh,
            String sync) {
        if (id == null || id.isBlank()) return;
        var existing = nodes.get(id);
        if (existing == null) {
            if (nodes.size() >= MAX_NODES) {
                truncated = true;
                return;
            }
            existing =
                    new MutableNode(
                            id,
                            schema,
                            table,
                            nodeKind == null ? "BASE_TABLE" : nodeKind);
            nodes.put(id, existing);
        }
        existing.merge(nodeKind, status, refresh, sync);
    }

    public void addEdge(String from, String to, String relation) {
        if (from == null || to == null || from.isBlank() || to.isBlank() || from.equals(to))
            return;
        edges.add(new EdgeKey(from, to, relation == null ? "VIEW_SOURCE" : relation));
    }

    public Map<String, Object> build() {
        var upstreamsMap = new LinkedHashMap<String, Set<String>>();
        for (var e : edges) {
            ensureNode(e.from());
            ensureNode(e.to());
            upstreamsMap.computeIfAbsent(e.to(), k -> new TreeSet<>()).add(e.from());
        }
        var nodeList = new ArrayList<Map<String, Object>>(nodes.size());
        int baseTables = 0;
        int views = 0;
        int mvs = 0;
        int external = 0;
        for (var n :
                nodes.values().stream().sorted(Comparator.comparing(x -> x.id)).toList()) {
            var upstreams = List.copyOf(upstreamsMap.getOrDefault(n.id, Set.of()));
            var externalSources =
                    upstreams.stream().filter(this::isExternal).toList();
            switch (n.kind) {
                case "MATERIALIZED_VIEW" -> mvs++;
                case "VIEW" -> views++;
                case "EXTERNAL_TABLE", "FOREIGN_TABLE" -> external++;
                default -> baseTables++;
            }
            var item = new LinkedHashMap<String, Object>();
            item.put("id", n.id);
            item.put("schema", n.schema);
            item.put("table", n.table);
            item.put("kind", n.kind);
            if (n.status != null) item.put("status", n.status);
            if (n.refresh != null) item.put("refresh", n.refresh);
            if (n.sync != null) item.put("sync", n.sync);
            item.put("upstreams", upstreams);
            item.put("externalSources", externalSources);
            nodeList.add(Collections.unmodifiableMap(item));
        }
        var edgeList =
                edges.stream()
                        .sorted(
                                Comparator.comparing(EdgeKey::from)
                                        .thenComparing(EdgeKey::to)
                                        .thenComparing(EdgeKey::relation))
                        .map(
                                e ->
                                        Map.<String, Object>of(
                                                "from", e.from(),
                                                "to", e.to(),
                                                "relation", e.relation()))
                        .toList();
        return Map.of(
                "kind", kind,
                "database", database,
                "generatedAt", Instant.now().toString(),
                "truncated", truncated,
                "nodes", nodeList,
                "edges", edgeList,
                "stats",
                Map.of(
                        "nodes", nodeList.size(),
                        "edges", edgeList.size(),
                        "baseTables", baseTables,
                        "views", views,
                        "materializedViews", mvs,
                        "externalSources", external));
    }

    private void ensureNode(String id) {
        if (nodes.containsKey(id)) return;
        String[] parts = id.split("\\.", -1);
        String schema;
        String table;
        if (parts.length >= 3) {
            schema = parts[0] + "." + parts[1];
            table = parts[2];
        } else if (parts.length == 2) {
            schema = parts[0];
            table = parts[1];
        } else {
            schema = "*".equals(database) ? "" : database;
            table = id;
        }
        String fallbackKind = isExternal(id) ? "EXTERNAL_TABLE" : "BASE_TABLE";
        addNode(id, schema, table, fallbackKind, null, null, null);
    }

    private boolean isExternal(String id) {
        if ("*".equals(database)) return false;
        int dot = id.indexOf('.');
        if (dot < 0) return false;
        if (id.indexOf('.', dot + 1) >= 0) return true; // catalog.schema.table
        return !id.substring(0, dot).equalsIgnoreCase(database);
    }

    /**
     * Extracts qualified upstream table references from a SQL query (VIEW / MV definition),
     * filtering out CTE names, comments, string literals, and scalar {@code FROM} functions.
     */
    public static List<String> extractSqlTableRefs(String sql, String defaultSchema) {
        if (sql == null || sql.isBlank()) return List.of();
        List<Token> tokens = tokenize(sql);
        Set<String> ctes = collectCtes(tokens);
        var refs = new LinkedHashSet<String>();
        var parenFuncStack = new ArrayDeque<String>();

        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            if ("(".equals(t.text())) {
                String prevWord = i > 0 && tokens.get(i - 1).isWord() ? tokens.get(i - 1).upper() : "";
                parenFuncStack.push(prevWord);
                continue;
            }
            if (")".equals(t.text())) {
                if (!parenFuncStack.isEmpty()) parenFuncStack.pop();
                continue;
            }
            if (!t.isWord()) continue;
            String kw = t.upper();
            boolean isFrom = "FROM".equals(kw);
            boolean isJoin = "JOIN".equals(kw);
            if (!isFrom && !isJoin) continue;
            if (isFrom && !parenFuncStack.isEmpty() && SCALAR_FROM_FUNCTIONS.contains(parenFuncStack.peek()))
                continue;

            int j = i + 1;
            while (j < tokens.size()) {
                Token cur = tokens.get(j);
                if ("LATERAL".equals(cur.upper())) {
                    j++;
                    continue;
                }
                if ("(".equals(cur.text()) || ")".equals(cur.text()) || ";".equals(cur.text())) break;
                if (!cur.isIdent()) break;

                // Read 1..3-part table identifier: [catalog.] [schema.] table
                List<String> parts = new ArrayList<>(3);
                int k = j;
                while (k < tokens.size() && parts.size() < 3) {
                    Token part = tokens.get(k);
                    if (!part.isIdent()) break;
                    parts.add(part.ident());
                    if (k + 2 < tokens.size() && ".".equals(tokens.get(k + 1).text()) && tokens.get(k + 2).isIdent()) {
                        k += 2;
                    } else {
                        k++;
                        break;
                    }
                }
                if (parts.isEmpty()) break;
                boolean followedByCall = k < tokens.size() && "(".equals(tokens.get(k).text());
                if (!followedByCall) {
                    String qualified = qualifyTableRef(parts, defaultSchema, ctes);
                    if (qualified != null) refs.add(qualified);
                }
                j = k;
                if (isJoin) break;
                // Advance past optional alias/hints until comma (multi-table FROM) or end of FROM list
                while (j < tokens.size()) {
                    Token next = tokens.get(j);
                    if (",".equals(next.text())) {
                        j++;
                        break;
                    }
                    if ("(".equals(next.text()) || ")".equals(next.text()) || ";".equals(next.text())) {
                        j = tokens.size();
                        break;
                    }
                    if (next.isWord() && TABLE_CLAUSE_END.contains(next.upper())) {
                        j = tokens.size();
                        break;
                    }
                    j++;
                }
            }
        }
        return List.copyOf(refs);
    }

    private static String qualifyTableRef(
            List<String> parts, String defaultSchema, Set<String> ctes) {
        if (parts.size() == 1) {
            String upper = parts.getFirst().toUpperCase(Locale.ROOT);
            if (SKIP_TABLES.contains(upper) || ctes.contains(parts.getFirst().toLowerCase(Locale.ROOT)))
                return null;
            return defaultSchema == null || defaultSchema.isBlank()
                    ? parts.getFirst()
                    : defaultSchema + "." + parts.getFirst();
        }
        if (parts.size() == 2) {
            return parts.get(0) + "." + parts.get(1);
        }
        // 3 parts: catalog.schema.table
        if ("internal".equalsIgnoreCase(parts.get(0))) return parts.get(1) + "." + parts.get(2);
        return parts.get(0) + "." + parts.get(1) + "." + parts.get(2);
    }

    private static final class CteScope {
        final int depth;
        boolean expectName = true;

        CteScope(int depth) {
            this.depth = depth;
        }
    }

    private static Set<String> collectCtes(List<Token> tokens) {
        var ctes = new HashSet<String>();
        var scopes = new ArrayDeque<CteScope>();
        int depth = 0;
        for (Token t : tokens) {
            if ("(".equals(t.text())) {
                depth++;
                continue;
            }
            if (")".equals(t.text())) {
                if (depth > 0) depth--;
                while (!scopes.isEmpty() && scopes.peek().depth > depth) scopes.pop();
                continue;
            }
            var top = scopes.peek();
            if (top != null && depth == top.depth) {
                if (top.expectName) {
                    if (t.isWord() && "RECURSIVE".equals(t.upper())) continue;
                    if (t.isIdent() && !"SELECT".equals(t.upper())) {
                        ctes.add(t.ident().toLowerCase(Locale.ROOT));
                        top.expectName = false;
                        continue;
                    }
                    scopes.pop();
                } else if (",".equals(t.text())) {
                    top.expectName = true;
                    continue;
                } else if (t.isWord()
                        && Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "MERGE").contains(t.upper())) {
                    scopes.pop();
                }
            }
            if (t.isWord() && "WITH".equals(t.upper())) {
                scopes.push(new CteScope(depth));
            }
        }
        return ctes;
    }

    private record Token(String text, boolean quoted) {
        boolean isWord() {
            return !quoted && !text.isEmpty() && Character.isLetter(text.charAt(0));
        }

        boolean isIdent() {
            return quoted || (!text.isEmpty() && (Character.isLetter(text.charAt(0)) || text.charAt(0) == '_'));
        }

        String upper() {
            return text.toUpperCase(Locale.ROOT);
        }

        String ident() {
            return text;
        }
    }

    private static List<Token> tokenize(String sql) {
        var out = new ArrayList<Token>();
        int n = sql.length();
        for (int i = 0; i < n; ) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i + 2);
                i = nl < 0 ? n : nl + 1;
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                continue;
            }
            if (c == '\'') {
                i++;
                while (i < n) {
                    char ch = sql.charAt(i++);
                    if (ch == '\\' && i < n) i++;
                    else if (ch == '\'') {
                        if (i < n && sql.charAt(i) == '\'') i++;
                        else break;
                    }
                }
                continue;
            }
            if (c == '`' || c == '"') {
                char quote = c;
                i++;
                var sb = new StringBuilder();
                while (i < n) {
                    char ch = sql.charAt(i++);
                    if (ch == quote) {
                        if (i < n && sql.charAt(i) == quote) sb.append(quote);
                        else break;
                        i++;
                    } else {
                        sb.append(ch);
                    }
                }
                if (!sb.isEmpty()) out.add(new Token(sb.toString(), true));
                continue;
            }
            if (c == '.' || c == ',' || c == '(' || c == ')' || c == ';') {
                out.add(new Token(String.valueOf(c), false));
                i++;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                i++;
                while (i < n) {
                    char ch = sql.charAt(i);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '$' || ch == '-') i++;
                    else break;
                }
                out.add(new Token(sql.substring(start, i), false));
                continue;
            }
            i++;
        }
        return out;
    }
}
