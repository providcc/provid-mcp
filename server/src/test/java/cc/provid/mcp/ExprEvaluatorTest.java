package cc.provid.mcp;

import cc.provid.mcp.action.core.ExprEvaluator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ExprEvaluatorTest {
    @Test
    void comparisonsAndBooleanLogic() {
        Map<String, Object> root = Map.of("input", Map.of("totalAmount", 84000, "qty", 10, "flag", true));
        assertEquals(Boolean.TRUE, ExprEvaluator.evaluate("input.totalAmount >= 50000 && input.qty > 0", root));
        assertEquals(Boolean.FALSE, ExprEvaluator.evaluate("input.totalAmount > 90000 || !input.flag", root));
        assertEquals(Boolean.TRUE, ExprEvaluator.evaluate("!(input.qty < 5)", root));
    }

    @Test
    void stringConcatAndMissingPath() {
        Map<String, Object> root = Map.of("input", Map.of("customerCode", "C-1", "version", 2));
        assertEquals("C-1:2", ExprEvaluator.evaluate("input.customerCode + ':' + input.version", root));
        assertNull(ExprEvaluator.evaluate("input.missing.deep", root));
    }

    @Test
    void templateResolutionKeepsSinglePlaceholderType() {
        Map<String, Object> root = Map.of("input", Map.of("qty", 12, "vendor", "10086"));
        Map<String, Object> template = Map.of(
                "quantity", "{{input.qty}}",
                "label", "vendor-{{input.vendor}}",
                "nested", List.of("{{input.qty}}")
        );
        @SuppressWarnings("unchecked")
        Map<String, Object> resolved = (Map<String, Object>) ExprEvaluator.resolveTemplate(template, root);
        assertEquals(12, resolved.get("quantity"));
        assertEquals("vendor-10086", resolved.get("label"));
        assertEquals(List.of(12), resolved.get("nested"));
    }
}
