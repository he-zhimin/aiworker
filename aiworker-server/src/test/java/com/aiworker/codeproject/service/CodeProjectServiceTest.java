package com.aiworker.codeproject.service;

import com.aiworker.agent.AgentService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodeProjectServiceTest {

    private final CodeProjectMapper mapper = mock(CodeProjectMapper.class);
    private final AgentService agentService = mock(AgentService.class);
    private final CodeProjectService service =
            new CodeProjectService(mapper, agentService, mock(BusinessDomainMapper.class));

    @Test
    void agentWithoutDomain_failsWithActionableMessage() {
        AgentEntity agent = new AgentEntity();
        agent.setId(1L);
        agent.setName("Demo-需求梳理");
        when(agentService.getAgent(1L)).thenReturn(agent);

        aiworkerException e = assertThrows(aiworkerException.class,
                () -> service.resolveForAgent(1L, null));
        assertTrue(e.getMessage().contains("未关联业务域"), e.getMessage());
    }

    @Test
    void defaultProjectResolvedWhenNoSlug() {
        when(agentService.getAgent(2L)).thenReturn(agentWithDomain(2L, 7L));
        CodeProjectEntity project = project("default", 7L);
        when(mapper.selectOne(any())).thenReturn(project);

        assertSame(project, service.resolveForAgent(2L, null));
    }

    @Test
    void missingDefault_failsWithHint() {
        when(agentService.getAgent(2L)).thenReturn(agentWithDomain(2L, 7L));
        when(mapper.selectOne(any())).thenReturn(null);

        aiworkerException e = assertThrows(aiworkerException.class,
                () -> service.resolveForAgent(2L, null));
        assertTrue(e.getMessage().contains("is_default=1"), e.getMessage());
    }

    @Test
    void unknownSlug_failsWithSlugInMessage() {
        when(agentService.getAgent(2L)).thenReturn(agentWithDomain(2L, 7L));
        when(mapper.selectOne(any())).thenReturn(null);

        aiworkerException e = assertThrows(aiworkerException.class,
                () -> service.resolveForAgent(2L, "demo-supplier"));
        assertTrue(e.getMessage().contains("demo-supplier"), e.getMessage());
    }

    @Test
    void disabledProjectRejected() {
        when(agentService.getAgent(2L)).thenReturn(agentWithDomain(2L, 7L));
        CodeProjectEntity project = project("legacy", 7L);
        project.setEnabled(0);
        when(mapper.selectOne(any())).thenReturn(project);

        aiworkerException e = assertThrows(aiworkerException.class,
                () -> service.resolveForAgent(2L, "legacy"));
        assertTrue(e.getMessage().contains("已停用"), e.getMessage());
    }

    @Test
    void createFillsPortableDefaults() {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setBusinessDomainId(7L);
        project.setName("Demo");
        project.setSlug("demo");

        CodeProjectEntity created = service.create(project);

        assertEquals("git", created.getVcs());
        assertEquals("none", created.getProvider());
        assertEquals("none", created.getBuildSystem());
        assertEquals(600, created.getTimeoutSecs());
        assertEquals(1, created.getEnabled());
        assertEquals(0, created.getDeleted());
        assertFalse(created.getIsDefault());
    }

    @Test
    void createRejectsPathLikeSlug() {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setBusinessDomainId(7L);
        project.setName("Demo");
        project.setSlug("../etc");

        aiworkerException e = assertThrows(aiworkerException.class, () -> service.create(project));
        assertTrue(e.getMessage().contains("slug"), e.getMessage());
    }

    private static AgentEntity agentWithDomain(Long id, Long domainId) {
        AgentEntity agent = new AgentEntity();
        agent.setId(id);
        agent.setName("agent-" + id);
        agent.setBusinessDomainId(domainId);
        return agent;
    }

    private static CodeProjectEntity project(String slug, Long domainId) {
        CodeProjectEntity p = new CodeProjectEntity();
        p.setId(10L);
        p.setBusinessDomainId(domainId);
        p.setSlug(slug);
        p.setName(slug);
        p.setEnabled(1);
        p.setDeleted(0);
        return p;
    }
}
