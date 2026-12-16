package cc.provid.mcp.data.core.spi;

import cc.provid.mcp.data.core.Access;

import java.util.List;

public interface ManagedPolicyGateway {
    void inspectOrApply(
            Access access,
            String toRegion,
            List<String> columns,
            List<String> grant,
            List<String> revoke,
            boolean apply,
            String manager,
            String password);
}
