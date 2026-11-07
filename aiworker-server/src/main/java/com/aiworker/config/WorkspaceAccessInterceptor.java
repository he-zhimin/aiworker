package com.aiworker.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.workspace.core.annotation.RequireGlobalAdmin;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;

/**
 * 授权拦截器（单公司内部部署）。
 *
 * <p>工作区不再承载「人类成员角色」，只作为资源分组。因此
 * {@link RequireWorkspaceRole} 的语义调整为：
 * <ul>
 *   <li>{@code viewer} / {@code member}：任意已登录账号即可；</li>
 *   <li>{@code admin} / {@code owner}：仅全局管理员；</li>
 *   <li>{@link RequireGlobalAdmin}：仅全局管理员。</li>
 * </ul>
 * 员工级可见性由 {@code AgentAccessInterceptor} + {@code agent_scope} 控制。
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceAccessInterceptor implements HandlerInterceptor {

    private final AuthService authService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RequireGlobalAdmin globalAdmin = handlerMethod.getMethodAnnotation(RequireGlobalAdmin.class);
        RequireWorkspaceRole workspaceRole = handlerMethod.getMethodAnnotation(RequireWorkspaceRole.class);
        if (globalAdmin == null && workspaceRole == null) {
            return true;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            // 未认证请求由 Spring Security 处理
            return true;
        }

        UserEntity user = authService.findByUsername(auth.getName());
        if (user == null) {
            sendForbidden(response, "User not found");
            return false;
        }
        boolean isGlobalAdmin = "admin".equalsIgnoreCase(user.getRole());

        if (globalAdmin != null) {
            if (!isGlobalAdmin) {
                log.warn("Global admin access denied: user={}, path={}", user.getUsername(), request.getRequestURI());
                sendForbidden(response, "Global administrator role required");
                return false;
            }
            return true;
        }

        // @RequireWorkspaceRole：admin/owner 等价于全局管理员；viewer/member 放行登录账号。
        String minRole = workspaceRole.value();
        if (("admin".equalsIgnoreCase(minRole) || "owner".equalsIgnoreCase(minRole)) && !isGlobalAdmin) {
            log.warn("Admin-only endpoint denied: user={}, path={}", user.getUsername(), request.getRequestURI());
            String reason = workspaceRole.message();
            sendForbidden(response,
                    reason == null || reason.isBlank() ? "Global administrator role required" : reason);
            return false;
        }
        return true;
    }

    private void sendForbidden(HttpServletResponse response, String message) throws Exception {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":403,\"msg\":\"" + message + "\",\"data\":null}");
    }
}