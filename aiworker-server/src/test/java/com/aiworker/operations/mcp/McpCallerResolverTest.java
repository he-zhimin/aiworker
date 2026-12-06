package com.aiworker.operations.mcp;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.pat.PersonalAccessTokenEntity;
import com.aiworker.auth.pat.PersonalAccessTokenService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpCallerResolverTest {

    @Test
    void requiresBearerToken() {
        McpCallerResolver resolver = new McpCallerResolver(mock(AuthService.class),
                mock(PersonalAccessTokenService.class));
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> resolver.resolve(McpTransportContext.EMPTY));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("Authorization"));
    }

    @Test
    void resolvesPatCallerAndWorkspace() {
        AuthService auth = mock(AuthService.class);
        PersonalAccessTokenService pats = mock(PersonalAccessTokenService.class);
        PersonalAccessTokenEntity pat = new PersonalAccessTokenEntity();
        pat.setUserId(42L);
        when(pats.findActiveByPlaintext("mc_abc")).thenReturn(Optional.of(pat));
        when(auth.findById(42L)).thenReturn(user(42L, "alice", "user"));

        Map<String, Object> ctx = new HashMap<>();
        ctx.put(McpCallerResolver.AUTHORIZATION, "Bearer mc_abc");
        ctx.put(McpCallerResolver.WORKSPACE, "9");
        ctx.put(McpCallerResolver.REMOTE_ADDRESS, "10.0.0.8");

        OperationCaller caller = new McpCallerResolver(auth, pats)
                .resolve(McpTransportContext.create(ctx));
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("alice", caller.username());
        assertEquals("mcp-http", caller.channel());
        assertEquals("10.0.0.8", caller.remoteAddress());
    }

    @Test
    void rejectsDisabledUser() {
        AuthService auth = mock(AuthService.class);
        PersonalAccessTokenService pats = mock(PersonalAccessTokenService.class);
        PersonalAccessTokenEntity pat = new PersonalAccessTokenEntity();
        pat.setUserId(42L);
        UserEntity disabled = user(42L, "alice", "user");
        disabled.setEnabled(false);
        when(pats.findActiveByPlaintext("mc_abc")).thenReturn(Optional.of(pat));
        when(auth.findById(42L)).thenReturn(disabled);

        Map<String, Object> ctx = Map.of(McpCallerResolver.AUTHORIZATION, "Bearer mc_abc");
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new McpCallerResolver(auth, pats).resolve(McpTransportContext.create(ctx)));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("alice"));
    }

    private static UserEntity user(long id, String username, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setEnabled(true);
        return user;
    }
}
