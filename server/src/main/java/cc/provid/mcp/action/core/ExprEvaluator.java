package cc.provid.mcp.action.core;

import cc.provid.mcp.platform.Problem;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic, sandboxed expression evaluator used for switch conditions,
 * guard rails, idempotency key expressions and {{...}} template resolution.
 * Supported: paths (input.x, steps.node.output.y), string/number/boolean/null
 * literals, == != >= <= > < && || ! + ( ) and string concatenation.
 */
public final class ExprEvaluator {
    private static final Pattern TEMPLATE = Pattern.compile("\\{\\{\\s*([^{}]*?)\\s*}}");

    private ExprEvaluator() {}

    public static Object evaluate(String expr, Map<String, Object> root) {
        if (expr == null || expr.isBlank()) {
            throw new Problem(400, "EMPTY_EXPRESSION", "表达式不能为空");
        }
        Parser parser = new Parser(expr, root);
        Object value = parser.parseOr();
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw new Problem(400, "BAD_EXPRESSION", "无法解析表达式: " + expr + " (位置 " + parser.pos + ")");
        }
        return value;
    }

    public static boolean evalBool(String expr, Map<String, Object> root) {
        return truthy(evaluate(expr, root));
    }

    public static String evalString(String expr, Map<String, Object> root) {
        Object value = evaluate(expr, root);
        return value == null ? null : String.valueOf(value);
    }

    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return new BigDecimal(n.toString()).compareTo(BigDecimal.ZERO) != 0;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof List<?> l) return !l.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        return true;
    }

    /** Resolve nested {{expr}} templates. A value that is exactly one placeholder keeps its original type. */
    public static Object resolveTemplate(Object value, Map<String, Object> root) {
        if (value instanceof String s) {
            Matcher m = TEMPLATE.matcher(s);
            if (m.matches()) {
                return evaluate(m.group(1), root);
            }
            if (!s.contains("{{")) return s;
            Matcher all = TEMPLATE.matcher(s);
            StringBuilder sb = new StringBuilder();
            while (all.find()) {
                Object resolved = evaluate(all.group(1), root);
                all.appendReplacement(sb, Matcher.quoteReplacement(resolved == null ? "" : String.valueOf(resolved)));
            }
            all.appendTail(sb);
            return sb.toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), resolveTemplate(e.getValue(), root));
            }
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object item : list) out.add(resolveTemplate(item, root));
            return out;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Object readPath(Object base, String path) {
        if (base == null || path == null || path.isEmpty()) return base;
        Object current = base;
        for (String segment : path.split("\\.")) {
            if (segment.isEmpty()) continue;
            if (current instanceof Map<?, ?> map) {
                current = map.get(segment);
            } else if (current instanceof List<?> list) {
                try {
                    int idx = Integer.parseInt(segment);
                    current = idx >= 0 && idx < list.size() ? list.get(idx) : null;
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                return null;
            }
            if (current == null) return null;
        }
        return current;
    }

    private static final class Parser {
        final String src;
        final Map<String, Object> root;
        int pos = 0;

        Parser(String src, Map<String, Object> root) {
            this.src = src;
            this.root = root;
        }

        boolean atEnd() {
            return pos >= src.length();
        }

        void skipWhitespace() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
        }

        boolean matchWord(String word) {
            skipWhitespace();
            if (!src.startsWith(word, pos)) return false;
            int end = pos + word.length();
            if (end < src.length()) {
                char c = src.charAt(end);
                if (Character.isLetterOrDigit(c) || c == '_') return false;
            }
            pos = end;
            return true;
        }

        boolean matchSymbol(String sym) {
            skipWhitespace();
            if (!src.startsWith(sym, pos)) return false;
            pos += sym.length();
            return true;
        }

        Object parseOr() {
            Object left = parseAnd();
            while (matchSymbol("||")) {
                Object right = parseAnd();
                left = truthy(left) || truthy(right);
            }
            return left;
        }

        Object parseAnd() {
            Object left = parseComparison();
            while (matchSymbol("&&")) {
                Object right = parseComparison();
                left = truthy(left) && truthy(right);
            }
            return left;
        }

        Object parseComparison() {
            Object left = parseAdditive();
            String op = null;
            for (String candidate : List.of("==", "!=", ">=", "<=", ">", "<")) {
                skipWhitespace();
                if (src.startsWith(candidate, pos)) {
                    // avoid treating "=" inside "==" etc. incorrectly; longest ops come first
                    op = candidate;
                    pos += candidate.length();
                    break;
                }
            }
            if (op == null) return left;
            Object right = parseAdditive();
            return compare(left, op, right);
        }

        Object parseAdditive() {
            Object left = parsePrimary();
            while (matchSymbol("+")) {
                Object right = parsePrimary();
                if (left instanceof String || right instanceof String) {
                    left = (left == null ? "" : String.valueOf(left)) + (right == null ? "" : String.valueOf(right));
                } else if (left instanceof Number a && right instanceof Number b) {
                    left = toBig(a).add(toBig(b));
                } else if (left == null) {
                    left = right;
                }
            }
            return left;
        }

        Object parsePrimary() {
            skipWhitespace();
            if (atEnd()) throw new Problem(400, "BAD_EXPRESSION", "表达式意外结束: " + src);
            char c = src.charAt(pos);
            if (c == '!') {
                if (src.startsWith("!=", pos)) {
                    throw new Problem(400, "BAD_EXPRESSION", "意外的 != : " + src);
                }
                pos++;
                return !truthy(parsePrimary());
            }
            if (c == '(') {
                pos++;
                Object inner = parseOr();
                skipWhitespace();
                if (atEnd() || src.charAt(pos) != ')') {
                    throw new Problem(400, "BAD_EXPRESSION", "缺少右括号: " + src);
                }
                pos++;
                return inner;
            }
            if (c == '\'' || c == '"') {
                return parseString(c);
            }
            if (Character.isDigit(c) || (c == '-' && pos + 1 < src.length() && Character.isDigit(src.charAt(pos + 1)))) {
                return parseNumber();
            }
            if (Character.isLetter(c) || c == '_') {
                int start = pos;
                while (pos < src.length()) {
                    char ch = src.charAt(pos);
                    if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.') pos++;
                    else break;
                }
                String ident = src.substring(start, pos);
                return switch (ident) {
                    case "true" -> Boolean.TRUE;
                    case "false" -> Boolean.FALSE;
                    case "null" -> null;
                    default -> readPath(root, ident);
                };
            }
            throw new Problem(400, "BAD_EXPRESSION", "无法解析字符 '" + c + "' in: " + src);
        }

        String parseString(char quote) {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char ch = src.charAt(pos++);
                if (ch == quote) return sb.toString();
                if (ch == '\\' && pos < src.length()) {
                    char esc = src.charAt(pos++);
                    sb.append(switch (esc) {
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        default -> esc;
                    });
                } else {
                    sb.append(ch);
                }
            }
            throw new Problem(400, "BAD_EXPRESSION", "字符串未闭合: " + src);
        }

        Object parseNumber() {
            int start = pos;
            if (src.charAt(pos) == '-') pos++;
            boolean decimal = false;
            while (pos < src.length()) {
                char ch = src.charAt(pos);
                if (Character.isDigit(ch)) pos++;
                else if (ch == '.' && !decimal) {
                    decimal = true;
                    pos++;
                } else break;
            }
            String text = src.substring(start, pos);
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                throw new Problem(400, "BAD_EXPRESSION", "非法数字: " + text);
            }
        }
    }

    private static BigDecimal toBig(Number n) {
        return new BigDecimal(n.toString());
    }

    private static boolean compare(Object left, String op, Object right) {
        if ("==".equals(op) || "!=".equals(op)) {
            boolean equal;
            if (left instanceof Number a && right instanceof Number b) {
                equal = toBig(a).compareTo(toBig(b)) == 0;
            } else {
                equal = java.util.Objects.equals(left, right);
            }
            return "==".equals(op) ? equal : !equal;
        }
        if (left == null || right == null) return false;
        int cmp;
        if (left instanceof Number a && right instanceof Number b) {
            cmp = toBig(a).compareTo(toBig(b));
        } else if (left instanceof String a && right instanceof String b) {
            cmp = a.compareTo(b);
        } else {
            return false;
        }
        return switch (op) {
            case ">" -> cmp > 0;
            case ">=" -> cmp >= 0;
            case "<" -> cmp < 0;
            case "<=" -> cmp <= 0;
            default -> false;
        };
    }
}
