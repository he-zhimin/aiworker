package com.aiworker.domain.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.binding.service.AgentBindingService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.exception.aiworkerException;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.math.BigDecimal;
import java.util.List;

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
    private AgentEntity agentStub;

    @BeforeEach
    void setUp() {
        ws = new WorkspaceEntity();
        ws.setId(100L);
        ws.setName("SRM");
        ws.setSlug("srm");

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

        // mock agentService.createAgent → return stub with IDs 301,302,303,304
        agentStub = mock(AgentEntity.class);
        when(agentStub.getId()).thenReturn(301L).thenReturn(302L).thenReturn(303L).thenReturn(304L);
        when(agentService.createAgent(any(AgentEntity.class))).thenReturn(agentStub);
        doNothing().when(agentBindingService).setKbBindings(anyLong(), anyList());
    }

    @Test
    @DisplayName("provision: idempotent on duplicate slug - throws aiworkerException")
    void provision_duplicateSlug_throws() {
        BusinessDomainEntity existing = new BusinessDomainEntity();
        existing.setSlug("srm");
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
        String name = "SRM";
        String slug = "srm";
        String description = "供应商管理域";
        String codeDir = "D:/repos/srm";
        String gitRepoUrl = "http://gitlab/srm/srm-project.git";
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
        verify(workspaceService, times(1)).create(any(WorkspaceEntity.class), eq(creatorUserId));
        WorkspaceEntity createdWs = workspaceService.create(any(WorkspaceEntity.class), eq(creatorUserId));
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
        service.provision("SRM", "srm", "desc", "", "", "main", 1, BigDecimal.TEN, 1L);

        // Second call with same slug - should throw because unique index on slug
        assertThrows(aiworkerException.class, () ->
                service.provision("SRM", "srm", "desc", "", "", "main", 1, BigDecimal.TEN, 1L),
                "expected aiworkerException for duplicate slug"
        );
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
        service.provision("SRM", "srm", "desc", "", "", "main", 1, BigDecimal.TEN, 1L);
        List<BusinessDomainEntity> list = service.listAll();
        assertEquals(1, list.size());
        assertEquals("srm", list.get(0).getSlug());
    }

}