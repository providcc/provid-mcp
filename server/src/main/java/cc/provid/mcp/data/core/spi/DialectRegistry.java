package cc.provid.mcp.data.core.spi;

import cc.provid.mcp.platform.Problem;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public final class DialectRegistry {
    private final Map<String, JdbcDialect> dialects;

    @Autowired
    public DialectRegistry(List<JdbcDialect> beans) {
        var map = new TreeMap<String, JdbcDialect>();
        for (var dialect : beans) map.put(dialect.kind(), dialect);
        for (var dialect : ServiceLoader.load(JdbcDialect.class))
            map.putIfAbsent(dialect.kind(), dialect);
        this.dialects = Collections.unmodifiableMap(map);
    }

    public static DialectRegistry defaults() {
        return new DialectRegistry(List.of());
    }

    public JdbcDialect require(String kind) {
        var dialect = dialects.get(kind);
        Problem.require(dialect != null, "WAREHOUSE_NOT_VERIFIED");
        return dialect;
    }

    public Optional<JdbcDialect> find(String kind) {
        return Optional.ofNullable(dialects.get(kind));
    }

    public Set<String> kinds() {
        return dialects.keySet();
    }

    public List<Map<String, Object>> capabilities() {
        return dialects.values().stream().map(JdbcDialect::capabilities).toList();
    }
}
