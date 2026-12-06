package com.aiworker.config;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkspaceAccessInterceptorTest {

    private AuthService authService;
    private WorkspaceService workspaces;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        workspaces = mock(WorkspaceService.class);
        TestingAuthenticationToken token = new TestingAuthenticationToken("alice", "pw");
        token.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(token);
        when(authService.findByUsername("alice")).thenReturn(user(42L, "alice", "user"));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rbacDisabled_viewerPassesMemberEndpoint() throws Exception {
        WorkspaceAccessInterceptor interceptor = new WorkspaceAccessInterceptor(authService);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(request("9"), response, handler("write")));
        assertEquals(200, response.getStatus());
        verifyNoInteractions(workspaces);
    }

    @Test
    void rbacEnabled_viewerDeniedOnMemberEndpoint() throws Exception {
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(false);
        WorkspaceAccessInterceptor interceptor = interceptor(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request("9"), response, handler("write")));
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("workspaceId=9"));
    }

    @Test
    void rbacEnabled_viewerPassesViewerEndpoint() throws Exception {
        when(workspaces.hasPermissionCached(9L, 42L, "viewer")).thenReturn(true);
        WorkspaceAccessInterceptor interceptor = interceptor(true);

        assertTrue(interceptor.preHandle(request("9"), new MockHttpServletResponse(), handler("read")));
    }

    @Test
    void rbacEnabled_memberPassesMemberEndpoint() throws Exception {
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(true);
        WorkspaceAccessInterceptor interceptor = interceptor(true);

        assertTrue(interceptor.preHandle(request("9"), new MockHttpServletResponse(), handler("write")));
    }

    @Test
    void rbacEnabled_nonMemberDeniedWithActionableMessage() throws Exception {
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(false);
        WorkspaceAccessInterceptor interceptor = interceptor(true);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request("9"), response, handler("write")));
        String body = response.getContentAsString();
        assertTrue(body.contains("minRole=member"), body);
        assertTrue(body.contains("workspaceId=9"), body);
        assertTrue(body.contains("username=alice"), body);
    }

    @Test
    void rbacEnabled_workspaceAdminPassesAdminEndpoint() throws Exception {
        when(workspaces.hasPermissionCached(9L, 42L, "admin")).thenReturn(true);
        WorkspaceAccessInterceptor interceptor = interceptor(true);

        assertTrue(interceptor.preHandle(request("9"), new MockHttpServletResponse(), handler("adminOnly")));
    }

    @Test
    void rbacEnabled_globalAdminBypassesMembership() throws Exception {
        when(authService.findByUsername("alice")).thenReturn(user(42L, "alice", "admin"));
        WorkspaceAccessInterceptor interceptor = interceptor(true);

        assertTrue(interceptor.preHandle(request("9"), new MockHttpServletResponse(), handler("write")));
        verify(workspaces, never()).hasPermissionCached(anyLong(), anyLong(), anyString());
    }

    @Test
    void missingHeaderFallsBackToDefaultWorkspace() throws Exception {
        when(workspaces.hasPermissionCached(WorkspaceDefaults.id(), 42L, "viewer")).thenReturn(true);
        WorkspaceAccessInterceptor interceptor = interceptor(true);

        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                handler("read")));
        verify(workspaces).hasPermissionCached(WorkspaceDefaults.id(), 42L, "viewer");
    }

    private WorkspaceAccessInterceptor interceptor(boolean rbacEnabled) {
        return new WorkspaceAccessInterceptor(authService, workspaces, rbacEnabled);
    }

    private static MockHttpServletRequest request(String workspaceId) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Workspace-Id", workspaceId);
        return request;
    }

    private static HandlerMethod handler(String method) {
        try {
            return new HandlerMethod(new DummyController(), DummyController.class.getMethod(method));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UserEntity user(long id, String username, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        return user;
    }

    static class DummyController {
        @RequireWorkspaceRole("member")
        public void write() {
        }

        @RequireWorkspaceRole("viewer")
        public void read() {
        }

        @RequireWorkspaceRole("admin")
        public void adminOnly() {
        }
    }
}
