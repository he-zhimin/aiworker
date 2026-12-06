package com.aiworker.operations;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
public class OperationCallerResolver {

    private final AuthService authService;

    public OperationCallerResolver(AuthService authService) {
        this.authService = authService;
    }

    public OperationCaller fromCurrentRequest() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getPrincipal())) {
            throw new aiworkerException(401, "operation unauthorized: reason=authentication required");
        }
        UserEntity user = authService.findByUsername(authentication.getName());
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new aiworkerException(401, "operation unauthorized: reason=user not found or disabled, username="
                    + authentication.getName());
        }
        ServletRequestAttributes attributes =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        long workspaceId = WorkspaceDefaults.id();
        String remoteAddress = null;
        if (attributes != null) {
            var request = attributes.getRequest();
            workspaceId = parseWorkspace(request.getHeader("X-Workspace-Id"));
            remoteAddress = request.getRemoteAddr();
        }
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(),
                user.getRole(), "rest", remoteAddress);
    }

    static long parseWorkspace(String header) {
        if (header == null || header.isBlank()) {
            return WorkspaceDefaults.id();
        }
        try {
            return WorkspaceDefaults.orDefault(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return WorkspaceDefaults.id();
        }
    }
}
