package cc.provid.mcp.action.core;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Minimal JSON-Schema-like validator used for AI form validation and schema_validate nodes. */
public final class InputValidator {
    private InputValidator() {}

    public static List<Map<String, String>> validate(JsonNode schema, Map<String, Object> input) {
        List<Map<String, String>> errors = new ArrayList<>();
        if (schema == null || !schema.isObject()) return errors;
        JsonNode required = schema.path("required");
        Map<String, Object> data = input == null ? Map.of() : input;
        if (required.isArray()) {
            for (JsonNode r : required) {
                String field = r.asText();
                Object value = data.get(field);
                if (value == null || (value instanceof String s && s.isBlank())) {
                    errors.add(err(field, "必填字段缺失"));
                }
            }
        }
        JsonNode props = schema.path("properties");
        if (props.isObject()) {
            if (!schema.path("additionalProperties").asBoolean(false))
                for (String key : data.keySet()) if (!props.has(key)) errors.add(err(key,"未声明的字段"));
            props.fields().forEachRemaining(entry -> {
                String field = entry.getKey();
                Object value = data.get(field);
                if (!data.containsKey(field)) return;
                if (value == null) {
                    errors.add(err(field,"不能为 null"));
                    return;
                }
                JsonNode def = entry.getValue();
                String type = def.path("type").asText("");
                if (!type.isBlank() && !typeMatches(type, value)) {
                    errors.add(err(field, "类型应为 " + type));
                    return;
                }
                if (def.has("enum") && def.get("enum").isArray()) {
                    boolean found = false;
                    for (JsonNode v : def.get("enum")) {
                        if (String.valueOf(value).equals(v.asText())) {
                            found = true;
                            break;
                        }
                    }
                    if (!found) errors.add(err(field, "取值必须在枚举范围内: " + def.get("enum")));
                }
                if (def.hasNonNull("pattern") && value instanceof String s) {
                    try {
                        if (!Pattern.compile(def.get("pattern").asText()).matcher(s).matches()) {
                            errors.add(err(field, "格式不符合要求: " + def.get("pattern").asText()));
                        }
                    } catch (Exception ignored) {
                        errors.add(err(field,"无效的校验规则"));
                    }
                }
                if (value instanceof Number n) {
                    BigDecimal num = new BigDecimal(n.toString());
                    if (def.has("minimum") && num.compareTo(def.get("minimum").decimalValue()) < 0) {
                        errors.add(err(field, "不能小于 " + def.get("minimum").asText()));
                    }
                    if (def.has("maximum") && num.compareTo(def.get("maximum").decimalValue()) > 0) {
                        errors.add(err(field, "不能大于 " + def.get("maximum").asText()));
                    }
                }
                if (value instanceof String s) {
                    if (def.has("minLength") && s.length() < def.get("minLength").asInt()) {
                        errors.add(err(field, "长度不能少于 " + def.get("minLength").asInt()));
                    }
                    if (def.has("maxLength") && s.length() > def.get("maxLength").asInt()) {
                        errors.add(err(field, "长度不能超过 " + def.get("maxLength").asInt()));
                    }
                }
            });
        }
        return errors;
    }

    private static boolean typeMatches(String type, Object value) {
        return switch (type) {
            case "string" -> value instanceof String;
            case "number" -> value instanceof Number;
            case "integer" -> value instanceof Integer || value instanceof Long || value instanceof BigInteger;
            case "boolean" -> value instanceof Boolean;
            case "array" -> value instanceof List<?>;
            case "object" -> value instanceof Map<?, ?>;
            default -> false;
        };
    }

    private static Map<String, String> err(String field, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("field", field);
        m.put("message", message);
        return m;
    }
}
