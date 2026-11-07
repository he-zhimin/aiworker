package com.aiworker.auth.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AgentAccessService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.common.result.R;

import java.io.IOException;

/**
 * 拦截 {@code /api/v1/agents/{agentId}/**}，校验当前账号是否有权访问该员工。
 *
 * <p>只处理数字 agentId 的路径；{@code /agents}、{@code /agents/all}、
 * {@code /agents/avatar}、{@code /agents/generate} 等非员工级路径直接放行。
 * 管理员与 {@code agent_scope=all} 账号不受限制。
 */
@Component
@RequiredArgsConstructor
public class AgentAccessInterceptor implements HandlerInterceptor {

    private static final String PREFIX = "/api/v1/agents/";

    private final AuthService authService;
    private final AgentAccessService agentAccessService;
    private final ObjectMapper objectMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String uri = request.getRequestURI();
        if (!uri.startsWith(PREFIX)) {
            return true;
        }
        String rest = uri.substring(PREFIX.length());
        String segment = rest.split("/", 2)[0];
        if (segment.isBlank() || !segment.chars().allMatch(Character::isDigit)) {
            return true;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return true; // Spring Security will reject unauthenticated requests
        }
        UserEntity user = authService.findByUsername(authentication.getName());
        if (user == null) {
            return true;
        }
        if (!agentAccessService.canAccess(user, Long.valueOf(segment))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            objectMapper.writeValue(response.getWriter(), R.fail(403, "无权访问该员工"));
            return false;
        }
        return true;
    }
}