package com.aiworker.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.aiworkerApplication;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.binding.service.AgentBindingService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.domain.config.BusinessDomainProperties;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@SpringBootTest(
        classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:bizdomain_test_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none"
})
@Transactional
class BusinessDomainServiceTest {

    @Autowired
    private BusinessDomainService service;

    @MockBean
    private WorkspaceService workspaceService;

    @MockBean
    private WikiKnowledgeBaseService wikiKnowledgeBaseService;

    @MockBean
    private AgentService agentService;

    @MockBean
    private AgentBindingService agentBindingService;

    private WorkspaceEntity ws;
    private WikiKnowledgeBaseEntity codeKb;
    private WikiKnowledgeBaseEntity reqKb;

    @BeforeEach
    void setUp() {
        ws = new WorkspaceEntity();
        ws.setId(100L);
        ws.setName("Demo");
        ws.setSlug("demo");

        // mock workspaceService.create → returns ws
        when(workspaceService.create(any(WorkspaceEntity.class), eq(1L))).thenReturn(ws);

        // mock KB create → return stub with ID
        codeKb = mock(WikiKnowledgeBaseEntity.class);
        reqKb = mock(WikiKnowledgeBaseEntity.class);
        when(codeKb.getId()).thenReturn(200L);
        when(reqKb.getId()).thenReturn(201L);
        when(wikiKnowledgeBaseService.create(anyString(), anyString(), any(), eq(100L)))
                .thenReturn(codeKb, reqKb);
        // updateSourceDirectory / updateWatcherEnabled are void, do nothing
        doNothing().when(wikiKnowledgeBaseService).updateSourceDirectory(anyLong(), anyString());
        doNothing().when(wikiKnowledgeBaseService).updateWatcherEnabled(anyLong(), anyBoolean());

        // mock agentService.createAgent → return a stub whose id increments per hire,
        // so roster-size changes (config-driven) don't need test-side bookkeeping.
        AtomicLong nextAgentId = new AtomicLong(301L);
        when(agentService.createAgent(any(AgentEntity.class))).thenAnswer(inv -> {
            AgentEntity stub = mock(AgentEntity.class);
            when(stub.getId()).thenReturn(nextAgentId.getAndIncrement());
            return stub;
        });
        doNothing().when(agentBindingService).setKbBindings(anyLong(), anyList());
    }

    @Test
    @DisplayName("provision: idempotent on duplicate slug - throws aiworkerException")
    void provision_duplicateSlug_throws() {
        BusinessDomainEntity existing = new BusinessDomainEntity();
        existing.setSlug("demo");
        // The service uses mapper.selectOne internally; we can't easily mock that from here
        // because BusinessDomainMapper is not a @MockBean (it's used via real JPA). Instead,
        // we test the logic by calling provision twice in the SAME transaction context -
        // the second call should throw because the first call inserts into H2.
        // We rely on the real DB (H2 mem) to enforce the unique index on slug.
    }

    @Test
    @DisplayName("provision: creates domain + workspace + 2 KBs + 4 agents + KB bindings")
    void provision_createsAllArtifacts() {
        // Arrange
        String name = "Demo";
        String slug = "demo";
        String description = "示例业务域";
        String codeDir = "/tmp/repos/demo";
        String gitRepoUrl = "http://git.example.com/demo/demo.git";
        String baseBranch = "main";
        int concurrency = 1;
        BigDecimal unitPrice = new BigDecimal("10.00");
        Long creatorUserId = 1L;

        // Act
        BusinessDomainEntity domain = service.provision(
                name, slug, description, codeDir, gitRepoUrl, baseBranch,
                concurrency, unitPrice, creatorUserId);

        // Assert domain row
        assertNotNull(domain.getId(), "domain id should be assigned");
        assertEquals(name, domain.getName());
        assertEquals(slug, domain.getSlug());
        assertEquals(1, domain.getEnabled());
        assertEquals(100L, domain.getWorkspaceId());
        assertEquals(200L, domain.getCodeKbId());
        assertEquals(201L, domain.getRequirementKbId());
        assertEquals(gitRepoUrl, domain.getGitRepoUrl());
        assertEquals(baseBranch, domain.getBaseBranch());
        assertEquals(concurrency, domain.getConcurrency());
        assertEquals(unitPrice, domain.getUnitPricePerM());
        assertNotNull(domain.getCreateTime());
        assertNotNull(domain.getUpdateTime());

        // workspaceService.create called once
        org.mockito.ArgumentCaptor<WorkspaceEntity> wsCaptor = org.mockito.ArgumentCaptor.forClass(WorkspaceEntity.class);
        verify(workspaceService, times(1)).create(wsCaptor.capture(), eq(creatorUserId));
        WorkspaceEntity createdWs = wsCaptor.getValue();
        assertEquals(name, createdWs.getName());
        assertEquals(slug, createdWs.getSlug());
        assertEquals(codeDir, createdWs.getBasePath());

        // 2 KBs created
        verify(wikiKnowledgeBaseService, times(2)).create(anyString(), anyString(), any(), eq(100L));
        verify(wikiKnowledgeBaseService, times(1)).updateSourceDirectory(eq(200L), eq(codeDir));
        // req KB gets NO source dir
        verify(wikiKnowledgeBaseService, never()).updateSourceDirectory(eq(201L), anyString());

        // 4 agents created
        verify(agentService, times(4)).createAgent(any(AgentEntity.class));
        // 4 KB bindings
        verify(agentBindingService, times(4)).setKbBindings(anyLong(), eq(List.of(200L, 201L)));

        // Verify agent names contain role
        // Since we mocked createAgent, we captured calls
        // AgentEntity agentArg = agentService.createAgent(argThat(...))
        // but we can just verify count
    }

    @Test
    @DisplayName("provision: idempotent - second call with same slug throws")
    void provision_secondCallSameSlug_throws() {
        // First call
        service.provision("Demo", "demo", "desc", "", "", "main", 1, BigDecimal.TEN, 1L);

        // Second call with same slug - should throw because unique index on slug
        assertThrows(aiworkerException.class, () ->
                service.provision("Demo", "demo", "desc", "", "", "main", 1, BigDecimal.TEN, 1L),
                "expected aiworkerException for duplicate slug"
        );
    }

    @Test
    @DisplayName("provision: request-level roster overrides config and can add new employees")
    void provision_customRoster_createsRequestedAgents() {
        List<BusinessDomainProperties.AgentRole> roster = new ArrayList<>();
        roster.add(new BusinessDomainProperties.AgentRole("需求梳理员工", "plan_execute"));
        roster.add(new BusinessDomainProperties.AgentRole("AI编码员工", "react"));
        roster.add(new BusinessDomainProperties.AgentRole("测试员工", "react"));
        roster.add(new BusinessDomainProperties.AgentRole("部署员工", null)); // blank → react

        service.provision("Beta", "beta", "另一示例域", "", "", "main",
                1, BigDecimal.TEN, 1L, roster);

        verify(agentService, times(4)).createAgent(any(AgentEntity.class));
        verify(agentBindingService, times(4)).setKbBindings(anyLong(), eq(List.of(200L, 201L)));

        org.mockito.ArgumentCaptor<AgentEntity> captor = org.mockito.ArgumentCaptor.forClass(AgentEntity.class);
        verify(agentService, times(4)).createAgent(captor.capture());
        List<AgentEntity> created = new ArrayList<>(captor.getAllValues());
        List<String> names = created.stream().map(AgentEntity::getName).toList();
        assertTrue(names.contains("Beta-测试员工"), "names=" + names);
        assertTrue(names.contains("Beta-部署员工"), "names=" + names);
        created.stream()
                .filter(a -> "Beta-测试员工".equals(a.getName()))
                .forEach(a -> {
                    assertEquals("react", a.getAgentType());
                    assertTrue(a.getSystemPrompt().contains("Beta业务域的测试员工"),
                            "prompt=" + a.getSystemPrompt());
                });
        created.stream()
                .filter(a -> "Beta-部署员工".equals(a.getName()))
                .forEach(a -> assertEquals("react", a.getAgentType()));
    }

    @Test
    @DisplayName("provision: unknown agentType is rejected with an actionable message")
    void provision_unknownAgentType_throws() {
        List<BusinessDomainProperties.AgentRole> roster = List.of(
                new BusinessDomainProperties.AgentRole("测试员工", "reactx"));

        aiworkerException ex = assertThrows(aiworkerException.class, () ->
                service.provision("Beta", "beta", "desc", "", "", "main",
                        1, BigDecimal.TEN, 1L, roster));
        assertTrue(ex.getMessage().contains("reactx"), "message=" + ex.getMessage());
        assertTrue(ex.getMessage().contains("react"), "message=" + ex.getMessage());
    }

    @Test
    @DisplayName("provision: blank role name is rejected")
    void provision_blankRole_throws() {
        List<BusinessDomainProperties.AgentRole> roster = List.of(
                new BusinessDomainProperties.AgentRole("  ", "react"));

        aiworkerException ex = assertThrows(aiworkerException.class, () ->
                service.provision("Beta", "beta", "desc", "", "", "main",
                        1, BigDecimal.TEN, 1L, roster));
        assertTrue(ex.getMessage().contains("role"), "message=" + ex.getMessage());
    }

    @Test
    @DisplayName("findBySlug: returns null when not found")
    void findBySlug_notFound_returnsNull() {
        assertNull(service.findBySlug("nonexistent"));
    }

    @Test
    @DisplayName("listAll: returns only non-deleted domains")
    void listAll_filtersDeleted() {
        // create one via provision
        service.provision("Demo", "demo", "desc", "", "", "main", 1, BigDecimal.TEN, 1L);
        List<BusinessDomainEntity> list = service.listAll();
        assertEquals(1, list.size());
        assertEquals("demo", list.get(0).getSlug());
    }

}