package com.aiworker.auth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.exception.aiworkerException;

import java.util.Set;

/**
 * 统一的员工可见范围守卫。
 *
 * <p>原先只有 {@code /api/v1/agents/{id}/**} 通过拦截器校验，其他直接接收
 * {@code agentId} 的接口（记忆、计划、看板、Wiki、团队等）会绕过
 * {@link AgentAccessService}。新增本组件后，这些接口统一调用
 * {@link #require(Long)} 或 {@link #canSee(Long)}，避免再按 URL 前缀漏检。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentScopeGuard {

    private static final String USER_ATTR = AgentScopeGuard.class.getName() + ".user";
    private static final String VISIBLE_ATTR = AgentScopeGuard.class.getName() + ".visibleAgentIds";

    private final AuthService authService;
    private final AgentAccessService agentAccessService;

    /** 当前登录账号；匿名或未登录返回 null。 */
    public UserEntity currentUser() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            Object cached = attrs.getAttribute(USER_ATTR, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof UserHolder holder) {
                return holder.user();
            }
        }
        UserEntity user = resolveCurrentUser();
        if (attrs != null) {
            attrs.setAttribute(USER_ATTR, new UserHolder(user), RequestAttributes.SCOPE_REQUEST);
        }
        return user;
    }

    private UserEntity resolveCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return authService.findByUsername(auth.getName());
    }

    /** 无权访问时抛出 403。 */
    public void require(Long agentId) {
        UserEntity user = currentUser();
        if (user == null) {
            throw new aiworkerException(401, "未登录");
        }
        if (!agentAccessService.canAccess(user, agentId)) {
            log.warn("Agent access denied: user={}, agentId={}", user.getUsername(), agentId);
            throw new aiworkerException(403, "无权访问该员工");
        }
    }

    /** null = 不限制（admin / scope=all）；否则返回可见员工 ID 集合。 */
    public Set<Long> visibleAgentIds() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            Object cached = attrs.getAttribute(VISIBLE_ATTR, RequestAttributes.SCOPE_REQUEST);
            if (cached instanceof VisibleHolder holder) {
                return holder.ids();
            }
        }
        Set<Long> ids = agentAccessService.visibleAgentIds(currentUser());
        if (attrs != null) {
            attrs.setAttribute(VISIBLE_ATTR, new VisibleHolder(ids), RequestAttributes.SCOPE_REQUEST);
        }
        return ids;
    }

    /**
     * 是否可见。{@code null} 视为不属于任何员工的系统数据，放行；
     * 受限账号遇到非数字或不在集合内的 ID 一律拒绝。
     */
    public boolean canSee(Long agentId) {
        if (agentId == null) {
            return true;
        }
        Set<Long> visible = visibleAgentIds();
        return visible == null || visible.contains(agentId);
    }

    /** 字符串形式的员工 ID（历史数据里 PlanEntity.agentId 是 String）。 */
    public boolean canSeeRef(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            return true;
        }
        Set<Long> visible = visibleAgentIds();
        if (visible == null) {
            return true;
        }
        try {
            return visible.contains(Long.valueOf(agentId.trim()));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** 非空字符串 ID 的强制校验，供 String 类型的 agentId 字段使用。 */
    public void requireRef(String agentId) {
        UserEntity user = currentUser();
        if (user == null) {
            throw new aiworkerException(401, "未登录");
        }
        if (!canSeeRef(agentId)) {
            log.warn("Agent access denied: user={}, agentId={}", user.getUsername(), agentId);
            throw new aiworkerException(403, "无权访问该员工");
        }
    }

    /** 请求级缓存包装，允许缓存 null（不限制）与空集合（无可见员工）。 */
    private record UserHolder(UserEntity user) {
    }

    private record VisibleHolder(Set<Long> ids) {
    }
}