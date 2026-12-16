package cc.provid.mcp.action.core;

import java.util.List;
import java.util.Map;

/**
 * Declarative node contract shared by backend validation/runtime, catalog API and the console.
 * effect: none (pure), read (external read), write (external side effect), notify (notification).
 */
public record NodeSpec(
        String kind,
        String title,
        String description,
        String category,
        String icon,
        String effect,
        boolean external,
        boolean connectionRequired,
        boolean debugOnly,
        boolean requiresPlugin,
        Map<String, Object> defaultConfig,
        Map<String, Object> configSchema,
        List<String> hints) {
}
