package cc.provid.mcp.action.infra;

import cc.provid.mcp.action.core.ConnectorPlugin;
import cc.provid.mcp.platform.Problem;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceLoader;

/** Discovers optional connector plugins without forcing broker/RPC clients into the core runtime. */
@Component
public class ConnectorPluginRegistry {
    private final Map<String, ConnectorPlugin> plugins = new LinkedHashMap<>();

    public ConnectorPluginRegistry() {
        reload();
    }

    public synchronized void reload() {
        plugins.clear();
        for (ConnectorPlugin plugin : ServiceLoader.load(ConnectorPlugin.class)) {
            try {
                if (plugin.nodeKind() == null || plugin.nodeKind().isBlank()) continue;
                plugins.put(plugin.nodeKind(), plugin);
            } catch (LinkageError ignored) {
                // A plugin whose optional dependency is missing is treated as not installed.
            }
        }
    }

    public boolean available(String nodeKind) {
        ConnectorPlugin plugin = plugins.get(nodeKind);
        return plugin != null && plugin.available();
    }

    public ConnectorPlugin require(String nodeKind) {
        ConnectorPlugin plugin = plugins.get(nodeKind);
        if (plugin == null || !plugin.available())
            throw new Problem(422, "CONNECTOR_PLUGIN_REQUIRED", "节点需要安装连接器插件: " + nodeKind);
        return plugin;
    }

    public Map<String, Object> invoke(String nodeKind, ConnectorPlugin.PluginContext context) throws Exception {
        return require(nodeKind).invoke(context);
    }
}
