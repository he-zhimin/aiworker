package com.aiworker.codeproject.service;

import com.aiworker.agent.AgentService;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodeProjectServiceWorkspaceTest {

    private final CodeProjectMapper mapper = mock(CodeProjectMapper.class);
    private final BusinessDomainMapper domains = mock(BusinessDomainMapper.class);
    private final CodeProjectService service =
            new CodeProjectService(mapper, mock(AgentService.class), domains);

    @Test
    void crossWorkspaceProjectIsNotFoundWithIds() {
        when(mapper.selectById(10L)).thenReturn(project(10L, 7L, 0));
        when(domains.selectById(7L)).thenReturn(domain(7L, 2L));

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> service.requireInWorkspace(10L, 9L));

        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("projectId=10"), error.getMessage());
        assertTrue(error.getMessage().contains("workspaceId=9"), error.getMessage());
    }

    @Test
    void sameWorkspaceProjectIsReturned() {
        when(mapper.selectById(10L)).thenReturn(project(10L, 7L, 0));
        when(domains.selectById(7L)).thenReturn(domain(7L, 9L));

        assertEquals(10L, service.requireInWorkspace(10L, 9L).getId());
    }

    @Test
    void deletedProjectIsNotFound() {
        when(mapper.selectById(10L)).thenReturn(project(10L, 7L, 1));

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> service.requireInWorkspace(10L, 9L));
        assertEquals(404, error.getCode());
    }

    @Test
    void missingDomainIsNotFound() {
        when(mapper.selectById(10L)).thenReturn(project(10L, 7L, 0));
        when(domains.selectById(7L)).thenReturn(null);

        assertThrows(aiworkerException.class, () -> service.requireInWorkspace(10L, 9L));
    }

    @Test
    void crossWorkspaceDomainIsNotFoundWithIds() {
        when(domains.selectById(7L)).thenReturn(domain(7L, 2L));

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> service.requireDomainInWorkspace(7L, 9L));
        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("businessDomainId=7"), error.getMessage());
        assertTrue(error.getMessage().contains("workspaceId=9"), error.getMessage());
    }

    private static CodeProjectEntity project(long id, long domainId, int deleted) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(id);
        project.setBusinessDomainId(domainId);
        project.setDeleted(deleted);
        project.setEnabled(1);
        return project;
    }

    private static BusinessDomainEntity domain(long id, long workspaceId) {
        BusinessDomainEntity domain = new BusinessDomainEntity();
        domain.setId(id);
        domain.setWorkspaceId(workspaceId);
        return domain;
    }
}
