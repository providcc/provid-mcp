package cc.provid.mcp.action.application;

import cc.provid.mcp.action.core.NodeCatalog;
import cc.provid.mcp.action.core.NodeSpec;
import cc.provid.mcp.action.infra.ConnectorPluginRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Serves the unified node catalog with runtime plugin availability. */
@Service
public class NodeCatalogService {
    private final ObjectMapper json;
    private final ConnectorPluginRegistry plugins;

    public NodeCatalogService(ObjectMapper json, ConnectorPluginRegistry plugins) {
        this.json = json;
        this.plugins = plugins;
    }

    public Map<String, Object> catalog() {
        List<Map<String, Object>> nodes = new ArrayList<>();
        for (NodeSpec spec : NodeCatalog.all()) {
            boolean available = !spec.requiresPlugin() || plugins.available(spec.kind());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("kind", spec.kind());
            item.put("title", spec.title());
            item.put("description", spec.description());
            item.put("category", spec.category());
            item.put("icon", spec.icon());
            item.put("effect", spec.effect());
            item.put("external", spec.external());
            item.put("connectionRequired", spec.connectionRequired());
            item.put("debugOnly", spec.debugOnly());
            item.put("requiresPlugin", spec.requiresPlugin());
            item.put("available", available);
            item.put("defaultConfig", json.convertValue(spec.defaultConfig(), Map.class));
            item.put("configSchema", json.convertValue(spec.configSchema(), Map.class));
            item.put("hints", spec.hints());
            nodes.add(item);
        }
        return Map.of("version", "1.0", "categories", NodeCatalog.CATEGORIES, "nodes", nodes);
    }
}
