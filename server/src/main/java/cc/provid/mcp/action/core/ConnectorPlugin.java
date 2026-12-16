package cc.provid.mcp.action.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

/** Optional connector plugin SPI loaded with ServiceLoader. */
public interface ConnectorPlugin {
    String nodeKind();

    default boolean available() {
        return true;
    }

    Map<String, Object> invoke(PluginContext context) throws Exception;

    record PluginContext(
            String connectionKind,
            String endpoint,
            Map<String, Object> connectionConfig,
            JsonNode nodeConfig,
            Map<String, Object> root,
            boolean dryRun,
            ObjectMapper json) {}
}
