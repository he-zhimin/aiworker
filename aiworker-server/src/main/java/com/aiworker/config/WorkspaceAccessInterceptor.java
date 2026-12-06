package com.aiworker.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.workspace.core.annotation.RequireGlobalAdmin;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.aiworker.workspace.core.service.WorkspaceService;

/**
 * 授权拦截器（单公司内部部署）。
 *
 * <p>{@link RequireWorkspaceRole} 有两种模式：
 * <ul>
 *   <li>默认（{@code aiworker.workspace.rbac.enabled=false}，保持旧行为）：
 *       {@code viewer} / {@code member} 任意已登录账号即可；{@code admin} /
 *       {@code owner} 仅全局管理员。</li>
 *   <li>RBAC 打开：按 {@code aiworker_workspace_member.role} 与最低角色比较；
 *       全局管理员仍直接放行。</li>
 * </ul>
 * {@link RequireGlobalAdmin} 始终仅全局管理员。员工级可见性由
 * {@code AgentAccessInterceptor} + {@code agent_scope} 控制。
 *
 * @author aiworker Team
 */
@Slf4j
@Component
public class WorkspaceAccessInterceptor implements HandlerInterceptor {

    private final AuthService authService;
    private final WorkspaceService workspaces;
    private final boolean rbacEnabled;

    /** Legacy装配：保持 RBAC 关闭时的旧语义。 */
    public WorkspaceAccessInterceptor(AuthService authService) {
        this(authService, null, false);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WorkspaceAccessInterceptor(AuthService authService, WorkspaceService workspaces,
                                      @Value("${aiworker.workspace.rbac.enabled:false}") boolean rbacEnabled) {
        this.authService = authService;
        this.workspaces = workspaces;
        this.rbacEnabled = rbacEnabled;
    }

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

        String minRole = workspaceRole.value() == null ? "viewer" : workspaceRole.value().trim().toLowerCase();

        if (!rbacEnabled) {
            // 旧语义：admin/owner 等价于全局管理员；viewer/member 放行登录账号。
            if (("admin".equals(minRole) || "owner".equals(minRole)) && !isGlobalAdmin) {
                log.warn("Admin-only endpoint denied: user={}, path={}", user.getUsername(), request.getRequestURI());
                String reason = workspaceRole.message();
                sendForbidden(response,
                        reason == null || reason.isBlank() ? "Global administrator role required" : reason);
                return false;
            }
            return true;
        }

        if (isGlobalAdmin) {
            return true;
        }

        long workspaceId = resolveWorkspaceId(request);
        if (workspaces == null || user.getId() == null
                || !workspaces.hasPermissionCached(workspaceId, user.getId(), minRole)) {
            log.warn("Workspace role denied: user={}, workspaceId={}, minRole={}, path={}",
                    user.getUsername(), workspaceId, minRole, request.getRequestURI());
            String reason = workspaceRole.message();
            String message = "Workspace permission denied: minRole=" + minRole
                    + ", workspaceId=" + workspaceId + ", username=" + user.getUsername()
                    + (reason == null || reason.isBlank() ? "" : ", reason=" + reason);
            sendForbidden(response, message);
            return false;
        }
        return true;
    }

    private static long resolveWorkspaceId(HttpServletRequest request) {
        String raw = request.getHeader("X-Workspace-Id");
        if (raw == null || raw.isBlank()) {
            return WorkspaceDefaults.id();
        }
        try {
            return WorkspaceDefaults.orDefault(Long.parseLong(raw.trim()));
        } catch (NumberFormatException e) {
            return WorkspaceDefaults.id();
        }
    }

    private void sendForbidden(HttpServletResponse response, String message) throws Exception {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":403,\"msg\":\"" + message + "\",\"data\":null}");
    }
}