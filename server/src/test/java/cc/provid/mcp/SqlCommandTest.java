package cc.provid.mcp;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.action.core.SqlCommand;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SqlCommandTest {
    @Test void bindsWholeValuesWithoutConvertingDecimalsOrNulls() throws Exception {
        var command = SqlCommand.compile("""
                INSERT INTO review(name,amount,note) VALUES ('{{input.name}}', {{input.amount}}, {{input.note}})
                """);
        assertEquals("INSERT INTO review(name,amount,note) VALUES (?, ?, ?)", command.sql());
        var bound = new ArrayList<Object>();
        var statement = (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy,method,args) -> {
                    assertEquals("setObject",method.getName());
                    assertEquals(bound.size()+1,args[0]);
                    bound.add(args[1]);
                    return null;
                });
        var amount = new BigDecimal("1234567890123456789.012345");
        Map<String,Object> input = new HashMap<>();
        input.put("name","O'Brien");
        input.put("amount", amount);
        input.put("note",null);
        command.bind(statement,Map.of("input",input));
        assertEquals(Arrays.asList("O'Brien",amount,null),bound);
    }

    @Test void rejectsInvalidTemplateAndUnboundSlots() {
        for (var sql : List.of("UPDATE demo SET note=?", "UPDATE demo SET note={{unknown.note}}",
                "UPDATE demo SET note={{input.note}}; DELETE FROM demo"))
            assertThrows(Problem.class, () -> SqlCommand.compile(sql));
    }
}
