package cc.provid.mcp.data.core;

import cc.provid.mcp.platform.Problem;
import static cc.provid.mcp.platform.Problem.require;

import java.time.*;
import java.util.*;
import java.util.function.Function;

public record Metric(
        String id,
        String name,
        List<String> aliases,
        String function,
        String field,
        String denominator,
        String dateField,
        String grain,
        String unit,
        List<String> requiredDimensions,
        String completeThrough,
        String denominatorThrough,
        String timeZone,
        String description,
        String currency) {
    public Metric {
        if (timeZone == null || timeZone.isBlank()) timeZone = "UTC";
        if (name == null) name = id;
        if (aliases == null) aliases = List.of();
        if (grain == null) grain = "undated";
        if (requiredDimensions == null) requiredDimensions = List.of();
    }

    public static Metric sum(String id, String field) {
        return new Metric(
                id, id, null, "sum", field, null, null, null, null, null, null, null, null, null,
                null);
    }

    public void validate(List<String> columns) {
        Problem.id(id);
        try {
            ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            throw new Problem(400, "INVALID_TIMEZONE");
        }
        require(
                columns.contains(field)
                        && columns.containsAll(requiredDimensions)
                        && !columns.contains(id)
                        && Set.of(
                                        "sum",
                                        "count",
                                        "distinct",
                                        "ratio",
                                        "per_distinct",
                                        "last",
                                        "last_by_group")
                                .contains(function),
                "INVALID_METRIC");
        require(!snapshot() || dateField != null, "SNAPSHOT_DATE_REQUIRED");
        require(
                derived()
                        ? denominator != null && columns.contains(denominator)
                        : denominator == null,
                "INVALID_DENOMINATOR");
        require(
                switch (grain) {
                    case "undated" -> dateField == null;
                    case "day", "month" -> dateField != null && columns.contains(dateField);
                    default -> false;
                },
                "INVALID_GRAIN");
        if (completeThrough != null) day(completeThrough);
        if (denominatorThrough != null) day(denominatorThrough);
    }

    public boolean snapshot() {
        return "last".equals(function) || "last_by_group".equals(function);
    }

    public boolean derived() {
        return "ratio".equals(function) || "per_distinct".equals(function);
    }

    public String expression(Function<String, String> quote) {
        String x = quote.apply(field);
        return switch (function) {
            case "sum", "last", "last_by_group" -> "SUM(" + x + ")";
            case "count" -> "COUNT(" + x + ")";
            case "distinct" -> "COUNT(DISTINCT " + x + ")";
            case "ratio", "per_distinct" -> {
                String y = quote.apply(denominator);
                String divisor =
                        function.equals("ratio") ? "SUM(" + y + ")" : "COUNT(DISTINCT " + y + ")";
                yield "ROUND(CAST(SUM(" + x + ") AS DECIMAL(38,8)) / NULLIF(" + divisor + ",0),2)";
            }
            default -> throw new Problem(400, "INVALID_METRIC");
        };
    }

    public Map<String, Object> definition() {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("name", name);
        out.put("aliases", aliases);
        out.put("function", function);
        out.put(
                "caliber",
                expression(Function.identity())
                        + (snapshot()
                                ? ("last".equals(function) ? " at global max " : " at group max ")
                                        + dateField
                                : ""));
        out.put("dependencies", derived() ? List.of(field, denominator) : List.of(field));
        out.put("grain", grain);
        out.put("date_field", dateField);
        out.put("unit", unit);
        out.put("time_zone", timeZone);
        out.put("description", description);
        out.put("currency", currency);
        out.put("null_policy", derived() ? "zero denominator returns null" : "ignore null inputs");
        out.put("rounding", derived() ? "2 decimal places" : "none");
        out.put("required_dimensions", requiredDimensions);
        out.put("not_for_finance", true);
        out.put("complete_through", confirmed());
        return out;
    }

    private static LocalDate day(Object value) {
        try {
            return LocalDate.parse(Objects.toString(value));
        } catch (DateTimeException e) {
            throw new Problem(400, "INVALID_DATE");
        }
    }

    private String confirmed() {
        if (!derived() || completeThrough == null) return completeThrough;
        if (denominatorThrough == null) return null;
        return day(completeThrough).isBefore(day(denominatorThrough))
                ? completeThrough
                : denominatorThrough;
    }

    public Map<String, Object> coverage(Object period) {
        if (period == null || confirmed() == null)
            return Map.of(
                    "complete",
                    false,
                    "status",
                    "unknown",
                    "requested_period",
                    period == null ? Map.of() : period,
                    "reason",
                    "NO_CONFIRMED_WATERMARK");
        var range = (Map<?, ?>) period;
        boolean complete =
                day(confirmed()).plusDays(1).compareTo(day(range.get("to_exclusive"))) >= 0;
        return Map.of(
                "status",
                complete ? "complete" : "partial",
                "complete",
                complete,
                "requested_period",
                period,
                "reason",
                complete ? "" : "WATERMARK_BEFORE_PERIOD_END",
                "confirmed_period",
                day(confirmed()).isBefore(day(range.get("from")))
                        ? Map.of()
                        : Map.of(
                                "from",
                                range.get("from"),
                                "to_exclusive",
                                complete
                                        ? range.get("to_exclusive")
                                        : day(confirmed()).plusDays(1).toString()),
                "complete_through",
                confirmed());
    }

    public void window(Object period, List<QueryPlan.Filter> filters) {
        if (dateField == null) {
            require(period == null, "UNDATED_METRIC");
            return;
        }
        if (!(period instanceof Map<?, ?> range)
                || !range.keySet().equals(Set.of("from", "to_exclusive")))
            throw new Problem(400, "PERIOD_REQUIRED");
        var from = day(range.get("from"));
        var to = day(range.get("to_exclusive"));
        require(to.isAfter(from), "INVALID_PERIOD");
        if ("month".equals(grain))
            require(from.getDayOfMonth() == 1 && to.getDayOfMonth() == 1, "MONTH_BOUNDARY");
        filters.add(new QueryPlan.Filter(dateField, "gte", List.of(from.toString())));
        filters.add(new QueryPlan.Filter(dateField, "lt", List.of(to.toString())));
    }
}
