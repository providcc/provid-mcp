package cc.provid.mcp;

import cc.provid.mcp.platform.Problem;
import cc.provid.mcp.data.application.Queries;
import cc.provid.mcp.platform.Secrets;
import cc.provid.mcp.data.core.*;
import cc.provid.mcp.data.infra.state.SqliteStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static cc.provid.mcp.data.core.StateStore.*;
import static org.junit.jupiter.api.Assertions.*;

class SeriesPolicyTest {
    @TempDir Path dir;
    Release release(String namespace, String table, List<String> columns) {
        return new Release("demo",namespace+"."+table,namespace,table,columns,null,null,1,true,
              List.of(Metric.sum("total_amount","amount")),null,null,null,null);
    }

    @Test void compileScope() {
        var rel = release("a","orders",List.of("order_id","amount"));
        var p = new Principal("demo","reader","test","east",false,1,Map.of(),true);
        var plan = QueryPlan.metrics(rel,Map.of("metric_ids", List.of("total_amount")));
        assertThrows(Problem.class, () -> plan.compile(rel,p,QueryPlan.SqlSyntax.MYSQL));
        var all = new Principal("demo","reader","test","*",false,1,Map.of(),true);
        assertFalse(plan.compile(rel,all,QueryPlan.SqlSyntax.MYSQL).sql().contains("WHERE"));
        var scoped = release("a","orders",List.of("region","order_id","amount"));
        var user = new Auth.Identity("test","alice",false,true,1,null,Long.MAX_VALUE);
        var access = new Access(user,null,"p",p,scoped);
        var args = Map.<String,Object>of("metric_ids",List.of("total_amount"),"dimensions",List.of("order_id","amount"));
        assertThrows(Problem.class, () -> QueryPlan.metrics(access,args));
        assertThrows(Problem.class, () -> QueryPlan.metrics(access, Map.of("metric_ids",List.of("total_amount"),
            "filters",List.of(Map.of("column","amount","values",List.of(1))))));
        var limited = new Principal("demo","reader","test","east",false,1,
            Map.of("a.orders",new Scope(scoped.columns(),null,List.of("region"),List.of())),true);
        assertEquals(List.of("region"),QueryPlan.metrics(new Access(user,null,"p",limited,scoped),
            Map.of("metric_ids",List.of("total_amount"),"dimensions",List.of("region"))).fields());
    }

    @Test void scopedCatalog() throws Exception {
        try (var db = new SqliteStore(dir.resolve("catalog"), new Secrets("test-master-key-0123456789-0123456789"))) {
            var auth = new Auth(db,"test-only-admin-pw");
            auth.create("admin","alice","test-only-alice-pw",false);
            var cols = List.of("region","amount","internal_label");
            var first = release("a","orders",cols);
            db.writeCatalog((s,cat)->{
                s.sources.put("demo",new Source("postgres","127.0.0.1",5432,"main",1));
                s.principals.put("reader",new Principal("demo","reader","test","east",false,1,
                        Map.of(first.dataset(),new Scope(List.of("region","amount"),List.of("total_amount")))));
                s.bindings.put("alice/demo","reader");
                var ids = new ArrayList<String>();
                var rels = new ArrayList<>(List.of(first,release("z","orders",List.of("region","amount"))));
                for(int i=0;i<55;i++) rels.add(release("b","orders_archive_"+i,List.of("region","amount")));
                for(var r:rels) { cat.putRelease(r); ids.add(r.dataset()); }
                cat.replaceGrants("alice/demo","demo",ids);
                return null;
            });
            var session = auth.authenticate("Bearer "+auth.login("alice","test-only-alice-pw"),true);
            var actor = auth.authenticate("Bearer "+auth.rotate(session,true),false);
            assertThrows(Problem.class, () -> db.readCatalog((s,c)->Access.resolve(s,c,actor,"demo","orders")));
            var q = new Queries(db,null,StateStore.JSON,null,null);
            var result = q.call(actor,"search_datasets",Map.of("query","internal_label"),()->true);
            assertEquals(0L,result.get("total"));
            assertEquals(57L,q.call(actor,"search_datasets",Map.of("query","amount"),()->true).get("total"));
        }
    }
}
