package cc.provid.mcp.action.core;

import cc.provid.mcp.platform.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import static cc.provid.mcp.action.core.Dsl.*;

/** Single active branch, with exclusive switches and terminal compensation handlers. */
public final class FlowPolicy {
    private FlowPolicy() {}
    private static final Set<String> EFFECTS = Set.of("http","soap","im_bot","postgres","mysql","doris","compensate");
    private static final Set<String> PURE = Set.of("mcp_action","webhook","schedule","mapping","schema_validate",
            "xml_json","script","switch","approval");

    public static boolean effect(String kind) { return EFFECTS.contains(kind); }
    public static boolean error(String label) {
        return label != null && label.toLowerCase(Locale.ROOT).matches(".*(异常|失败|补偿|error|fail).*");
    }

    public static void validate(JsonNode dsl, String tier) {
        String problem = Dsl.validate(dsl);
        if (problem != null) throw new Problem(422,"INVALID_DSL",problem);
        if (!Set.of("high_risk","guarded_write","safe_write").contains(tier)) fail("BAD_RISK_TIER");
        var nodes = Dsl.nodes(dsl);
        if (nodes.size()>256) fail("FLOW_TOO_LARGE");
        var byId = new HashMap<String,NodeDef>();
        var outgoing = new HashMap<String,List<EdgeDef>>();
        var incoming = new HashSet<String>();
        for (var n:nodes) {
            byId.put(n.id(),n);
            if (!effect(n.kind()) && !PURE.contains(n.kind())) fail("CONNECTOR_NOT_IMPLEMENTED");
            var cfg = n.config();
            boolean jdbc = Set.of("postgres","mysql","doris").contains(n.kind());
            boolean compensation = "compensate".equals(n.kind());
            if (jdbc || (compensation && cfg != null && cfg.has("sql"))) {
                var sql = SqlCommand.compile(cfg == null ? "" : cfg.path("sql").asText(""));
                if (compensation && sql.sql().regionMatches(true,0,"select",0,6))
                    fail("UNCONFIRMED_COMPENSATION");
                if (cfg.has("expectedRows") && (!cfg.get("expectedRows").isInt() || cfg.get("expectedRows").intValue()<1))
                    fail("BAD_ROW_COUNT");
            } else if (compensation && (cfg == null || !cfg.hasNonNull("bodyJson")
                    || cfg.path("path").asText("").isBlank()
                    || !Set.of("POST","PUT","PATCH","DELETE").contains(cfg.path("method").asText("POST").toUpperCase(Locale.ROOT)))) {
                fail("UNCONFIRMED_COMPENSATION");
            }
        }
        for (var e:edges(dsl)) {
            incoming.add(e.target());
            outgoing.computeIfAbsent(e.source(), k -> new ArrayList<>()).add(e);
            if (error(e.label()) != byId.get(e.target()).kind().equals("compensate")) fail("INVALID_HANDLER");
        }
        var roots = nodes.stream().filter(n -> !incoming.contains(n.id())).toList();
        if (roots.size()!=1 || !Set.of("mcp_action","webhook","schedule").contains(roots.getFirst().kind()))
            fail("INVALID_ENTRY");
        var seen = new HashSet<State>();
        walk(new State(roots.getFirst().id(),false),tier,byId,outgoing,new HashSet<>(),seen);
        if (seen.stream().map(State::id).distinct().count()!=nodes.size()) fail("UNREACHABLE_NODE");
    }

    private record State(String id, boolean approved) {}
    private static void walk(State state, String tier, Map<String,NodeDef> nodes,
                             Map<String,List<EdgeDef>> edges, Set<String> active, Set<State> seen) {
        if (!active.add(state.id())) fail("CYCLIC_FLOW");
        if (seen.add(state)) {
            var node = nodes.get(state.id());
            boolean approved = state.approved() || node.kind().equals("approval");
            var out = edges.getOrDefault(state.id(), List.of());
            if ("high_risk".equals(tier) && !approved && (effect(node.kind()) || out.isEmpty()))
                fail("APPROVAL_REQUIRED");
            if (node.kind().equals("compensate") && !out.isEmpty()) fail("INVALID_HANDLER");
            if (node.kind().equals("switch")) {
                if (node.config()==null || out.size()!=2) fail("INVALID_SWITCH");
                var yes = node.config().path("trueLabel").asText("true");
                var no = node.config().path("falseLabel").asText("false");
                var labels = out.stream().map(EdgeDef::label).toList();
                if (yes.equals(no) || !labels.contains(yes) || !labels.contains(no)) fail("INVALID_SWITCH");
            } else if (out.stream().filter(e -> !error(e.label())).count()>1) fail("PARALLEL_FLOW_UNSUPPORTED");
            for (var e:out) walk(new State(e.target(),approved),tier,nodes,edges,active,seen);
        }
        active.remove(state.id());
    }
    private static void fail(String code) { throw new Problem(422,code); }
}
