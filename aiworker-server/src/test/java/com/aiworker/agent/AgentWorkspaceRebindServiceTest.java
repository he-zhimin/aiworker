package com.aiworker.agent;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.service.AgentWorkspaceRebindService;
import com.aiworker.aiworkerApplication;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:agent_rebind_test_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none"
})
class AgentWorkspaceRebindServiceTest {

    private static final AtomicLong SEQ = new AtomicLong(70_000L);

    @Autowired
    private AgentService agentService;
    @Autowired
    private AgentWorkspaceRebindService rebindService;
    @Autowired
    private WorkspaceService workspaceService;
    @Autowired
    private ConversationMapper conversationMapper;

    private WorkspaceEntity sourceWorkspace;
    private WorkspaceEntity targetWorkspace;

    @BeforeEach
    void setUp() {
        long id = SEQ.getAndIncrement();
        sourceWorkspace = workspaceService.create(workspace(
                "rebind-source-" + id, "data/rebind-source-" + id), 1L);
        targetWorkspace = workspaceService.create(workspace(
                "rebind-target-" + id, "data/rebind-target-" + id), 1L);
    }

    private WorkspaceEntity workspace(String name, String basePath) {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setName(name);
        ws.setBasePath(Paths.get(basePath).toAbsolutePath().normalize().toString());
        return ws;
    }

    private AgentEntity agent(String name, long workspaceId) {
        AgentEntity agent = new AgentEntity();
        agent.setName(name);
        agent.setDescription("rebind test");
        agent.setAgentType("react");
        agent.setSystemPrompt("");
        agent.setMaxIterations(10);
        agent.setWorkspaceId(workspaceId);
        return agent;
    }

    private AgentEntity candidateFrom(AgentEntity existing) {
        AgentEntity candidate = new AgentEntity();
        BeanUtils.copyProperties(existing, candidate);
        return candidate;
    }

    @Test
    @DisplayName("改绑迁移会话、改写绝对路径的工作目录，并清空跨工作区能力绑定")
    void rebindMovesConversationAndRewritesBasePath() {
        AgentEntity existing = agentService.createAgent(agent("Rebind-Me", sourceWorkspace.getId()));
        existing.setPrimaryKbId(999L);
        existing.setWorkspaceBasePath(Paths.get(sourceWorkspace.getBasePath())
                .resolve("projects/demo").toString());

        String conversationId = "rebind-" + UUID.randomUUID();
        ConversationEntity conversation = new ConversationEntity();
        conversation.setConversationId(conversationId);
        conversation.setTitle("rebind test");
        conversation.setAgentId(existing.getId());
        conversation.setWorkspaceId(sourceWorkspace.getId());
        conversation.setUsername("tester");
        conversation.setMessageCount(0);
        conversation.setLastActiveTime(java.time.LocalDateTime.now());
        conversation.setStreamStatus("idle");
        conversationMapper.insert(conversation);

        AgentEntity candidate = candidateFrom(existing);
        candidate.setWorkspaceId(targetWorkspace.getId());

        AgentEntity updated = rebindService.rebind(existing, candidate);

        assertEquals(targetWorkspace.getId(), updated.getWorkspaceId());
        assertEquals(Paths.get("projects", "demo").toString(), updated.getWorkspaceBasePath());
        assertNull(updated.getPrimaryKbId());
        assertTrue(Boolean.TRUE.equals(updated.getSkillsDisabled()));
        assertTrue(Boolean.TRUE.equals(updated.getWikiDisabled()));
        assertEquals(targetWorkspace.getId(),
                conversationMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ConversationEntity>()
                                .eq(ConversationEntity::getConversationId, conversationId))
                        .get(0).getWorkspaceId());
    }

    @Test
    @DisplayName("改绑到已有同名员工的目标工作区时返回业务码 409")
    void rebindRejectsDuplicateNameInTargetWorkspace() {
        agentService.createAgent(agent("Duplicate", targetWorkspace.getId()));
        AgentEntity existing = agentService.createAgent(agent("Duplicate", sourceWorkspace.getId()));

        AgentEntity candidate = candidateFrom(existing);
        candidate.setWorkspaceId(targetWorkspace.getId());

        aiworkerException ex = assertThrows(aiworkerException.class,
                () -> rebindService.rebind(existing, candidate));
        assertEquals(409, ex.getCode());
        assertEquals("err.agent.duplicate_name", ex.getMsgKey());
        assertEquals(sourceWorkspace.getId(), agentService.getAgent(existing.getId()).getWorkspaceId());
    }

    @Test
    @DisplayName("已经是目标工作区的员工不触发迁移逻辑")
    void rebindIsNoOpWhenWorkspaceUnchanged() {
        AgentEntity existing = agentService.createAgent(agent("Same-Workspace", targetWorkspace.getId()));
        AgentEntity candidate = candidateFrom(existing);

        AgentEntity updated = rebindService.rebind(existing, candidate);

        assertEquals(targetWorkspace.getId(), updated.getWorkspaceId());
    }
}
