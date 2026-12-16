package cc.provid.mcp.platform;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** Reads the authenticated console user set by the single security filter. */
public final class RequestActor {
    private RequestActor() {}

    public static AuthService.PlatformUser current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) throw new Problem(401, "UNAUTHORIZED", "请先登录控制台");
        Object value = attrs.getAttribute("platformUser", RequestAttributes.SCOPE_REQUEST);
        if (value instanceof AuthService.PlatformUser user) return user;
        throw new Problem(401, "UNAUTHORIZED", "请先登录控制台");
    }

    public static AuthService.PlatformUser requireAdmin() {
        var user = current();
        if (!user.admin()) throw new Problem(403, "ADMIN_REQUIRED", "需要管理员权限");
        return user;
    }
}
