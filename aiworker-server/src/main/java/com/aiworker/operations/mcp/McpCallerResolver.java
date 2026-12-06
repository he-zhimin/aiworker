package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.pat.PersonalAccessTokenEntity;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class McpCallerResolver {

    public static final String AUTHORIZATION = "authorization";
    public static final String WORKSPACE = "workspaceId";
    public static final String REMOTE_ADDRESS = "remoteAddress";

    private final AuthService authService;
    private final PersonalAccessTokenService patService;

    public McpCallerResolver(AuthService authService, PersonalAccessTokenService patService) {
        this.authService = authService;
        this.patService = patService;
    }

    public OperationCaller resolve(McpTransportContext context) {
        String header = value(context, AUTHORIZATION);
        if (header == null || header.isBlank()) {
            throw new aiworkerException(401, "authentication required: mcp caller must send "
                    + "Authorization: Bearer <token>");
        }
        String token = header.startsWith("Bearer ") ? header.substring(7).trim() : header.trim();
        if (token.isEmpty()) {
            throw new aiworkerException(401, "authentication required: mcp caller sent an empty bearer token");
        }
        UserEntity user = verifyToken(token);
        long workspaceId = OperationCallerResolverSupport.parseWorkspace(value(context, WORKSPACE));
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(), user.getRole(),
                "mcp-http", value(context, REMOTE_ADDRESS));
    }

    public UserEntity verifyToken(String token) {
        UserEntity user;
        if (token.startsWith(PersonalAccessTokenService.PAT_PREFIX)) {
            Optional<PersonalAccessTokenEntity> pat = patService.findActiveByPlaintext(token);
            if (pat.isEmpty()) {
                throw new aiworkerException(401, "authentication failed: invalid or expired personal access token");
            }
            user = authService.findById(pat.get().getUserId());
        } else {
            var claims = authService.parseClaims(token);
            if (claims == null) {
                throw new aiworkerException(401, "authentication failed: invalid or expired token");
            }
            user = authService.findByUsername(claims.getSubject());
        }
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new aiworkerException(401, "authentication failed: user not found or disabled, username="
                    + (user == null ? "<unknown>" : user.getUsername()));
        }
        return user;
    }

    private static String value(McpTransportContext context, String key) {
        if (context == null) {
            return null;
        }
        Object value = context.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
