package com.aiworker.operations;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationCallerResolverTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void resolvesWorkspaceHeaderAndGlobalRole() {
        AuthService auth = mock(AuthService.class);
        when(auth.findByUsername("alice")).thenReturn(user(42L, "alice", "user"));
        authenticate("alice");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Workspace-Id", "9");
        request.setRemoteAddr("10.0.0.8");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        OperationCaller caller = new OperationCallerResolver(auth).fromCurrentRequest();
        assertEquals(9L, caller.workspaceId());
        assertEquals(42L, caller.userId());
        assertEquals("user", caller.globalRole());
        assertEquals("rest", caller.channel());
        assertEquals("10.0.0.8", caller.remoteAddress());
    }

    @Test
    void anonymousRequestIsRejected() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new OperationCallerResolver(mock(AuthService.class)).fromCurrentRequest());
        assertEquals(401, e.getCode());
    }

    @Test
    void controllerListDelegatesToCatalog() {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        when(catalog.definitions()).thenReturn(java.util.List.of());
        OperationCallerResolver resolver = mock(OperationCallerResolver.class);
        var response = new OperationController(catalog, resolver).list();
        assertEquals(200, response.getCode());
    }

    @Test
    void controllerInvokePassesArgumentsAndCaller() {
        OperationCatalogService catalog = mock(OperationCatalogService.class);
        OperationCallerResolver resolver = mock(OperationCallerResolver.class);
        OperationCaller caller = new OperationCaller(9L, 42L, "alice", "user", "rest", null);
        when(resolver.fromCurrentRequest()).thenReturn(caller);
        when(catalog.invoke(caller, "requirement.list", java.util.Map.of("status", "open")))
                .thenReturn(java.util.List.of("r1"));

        var response = new OperationController(catalog, resolver)
                .invoke("requirement.list", new OperationController.InvokeBody(java.util.Map.of("status", "open")));
        assertEquals(200, response.getCode());
        assertEquals(java.util.List.of("r1"), response.getData());
    }

    private static void authenticate(String username) {
        TestingAuthenticationToken token = new TestingAuthenticationToken(username, "pw");
        token.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(token);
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
