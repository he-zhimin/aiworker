package com.aiworker.security;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.i18n.I18nService;
import com.aiworker.requirement.RequirementDeliveryService;
import com.aiworker.requirement.RequirementService;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.requirement.repository.RequirementDeliveryMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import com.aiworker.sandbox.SandboxProperties;
import com.aiworker.security.credentials.CredentialResolver;
import com.aiworker.tool.builtin.ShellExecuteTool;
import com.aiworker.tool.document.GeneratedFileCache;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Phase 6 acceptance: workspace RBAC, cross-tenant delivery refusal,
 * sandbox-only fail-closed execution, and credential-free ACP environments.
 */
class Phase6TrustAcceptanceTest {

    @BeforeEach
    void authenticate() {
        TestingAuthenticationToken token = new TestingAuthenticationToken("alice", "pw");
        token.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void viewerCannotWriteButMemberCan() throws Exception {
        AuthService authService = mock(AuthService.class);
        WorkspaceService workspaces = mock(WorkspaceService.class);
        when(authService.findByUsername("alice")).thenReturn(user(42L, "user"));
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(false);

        com.aiworker.config.WorkspaceAccessInterceptor interceptor =
                new com.aiworker.config.WorkspaceAccessInterceptor(authService, workspaces, true);

        MockHttpServletResponse denied = new MockHttpServletResponse();
        assertFalse(interceptor.preHandle(request("9"), denied, handler("write")));
        assertEquals(403, denied.getStatus());
        assertTrue(denied.getContentAsString().contains("workspaceId=9"));

        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(true);
        assertTrue(interceptor.preHandle(request("9"), new MockHttpServletResponse(), handler("write")));
    }

    @Test
    void crossWorkspaceProjectCannotBeDelivered() {
        RequirementService requirements = mock(RequirementService.class);
        RequirementMapper requirementMapper = mock(RequirementMapper.class);
        RequirementDeliveryMapper deliveries = mock(RequirementDeliveryMapper.class);
        CodeProjectMapper projects = mock(CodeProjectMapper.class);
        BusinessDomainMapper domains = mock(BusinessDomainMapper.class);
        PullRequestProviderFactory providers = mock(PullRequestProviderFactory.class);

        RequirementEntity requirement = new RequirementEntity();
        requirement.setId(1L);
        requirement.setWorkspaceId(99L);
        requirement.setStatus("open");
        when(requirements.require(99L, 1L)).thenReturn(requirement);

        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(10L);
        project.setBusinessDomainId(7L);
        project.setDeleted(0);
        when(projects.selectById(10L)).thenReturn(project);

        BusinessDomainEntity foreign = new BusinessDomainEntity();
        foreign.setId(7L);
        foreign.setWorkspaceId(2L);
        when(domains.selectById(7L)).thenReturn(foreign);

        RequirementDeliveryService service = new RequirementDeliveryService(
                requirements, requirementMapper, deliveries, projects, domains, providers,
                new CredentialResolver(key -> null));

        aiworkerException error = assertThrows(aiworkerException.class, () -> service.open(99L, 1L,
                new RequirementDeliveryService.DeliveryRequest(10L, "feat/x", "main", "T", null, null),
                7L, false));

        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("projectId=10"), error.getMessage());
        assertTrue(error.getMessage().contains("workspaceId=99"), error.getMessage());
        verify(providers, never()).resolve(any());
    }

    @Test
    void sandboxOnlyWithoutSandboxFailsClosedOnHost() throws Exception {
        SandboxProperties props = new SandboxProperties();
        props.setTrustMode(SandboxProperties.TrustMode.SandboxOnly);
        ShellExecuteTool tool = new ShellExecuteTool(
                mock(I18nService.class), mock(GeneratedFileCache.class),
                (com.aiworker.sandbox.SandboxService) null, props);

        Path marker = Files.createTempDirectory("phase6-trust").resolve("marker.txt");
        Files.deleteIfExists(marker);

        String result = tool.execute_shell_command("echo x > \"" + marker + "\"", 5, null);

        assertTrue(result.contains("trustMode=sandbox-only"), result);
        assertFalse(Files.exists(marker), "host must not execute under sandbox-only");
    }

    @Test
    void acpInheritedEnvironmentCarriesNoTokens() {
        java.util.Map<String, String> env = com.aiworker.acp.client.AcpStdioClient.prepareEnvironment(
                new java.util.HashMap<>(java.util.Map.of(
                        "AIWORKER_GIT_TOKEN", "git",
                        "AIWORKER_PR_TOKEN", "pr",
                        "PATH", "/usr/bin")),
                null);

        assertFalse(env.containsKey("AIWORKER_GIT_TOKEN"));
        assertFalse(env.containsKey("AIWORKER_PR_TOKEN"));
        assertEquals("/usr/bin", env.get("PATH"));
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

    private static UserEntity user(long id, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setUsername("alice");
        user.setRole(role);
        return user;
    }

    static class DummyController {
        @RequireWorkspaceRole("member")
        public void write() {
        }
    }
}
