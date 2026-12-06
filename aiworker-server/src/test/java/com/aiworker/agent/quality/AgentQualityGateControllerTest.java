package com.aiworker.agent.quality;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.controller.AgentQualityGateController;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.aiworkerApplication;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:quality_gate_ctrl_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none"
})
class AgentQualityGateControllerTest {

    @Autowired AgentQualityGateController controller;
    @Autowired AgentMapper agents;

    @Test
    void crudStaysInsideOwnWorkspace() {
        long agentId = createAgent(9L);
        R<AgentQualityGateEntity> created = controller.create(agentId, definition("lint"), 9L);
        assertEquals(200, created.getCode());
        AgentQualityGateEntity gate = created.getData();
        assertEquals("lint", gate.getName());
        assertEquals(9L, gate.getWorkspaceId());

        R<List<AgentQualityGateEntity>> listed = controller.list(agentId, 9L);
        assertEquals(1, listed.getData().size());

        R<AgentQualityGateEntity> updated = controller.update(agentId, gate.getId(),
                definition("lint-v2"), 9L);
        assertEquals("lint-v2", updated.getData().getName());

        controller.delete(agentId, gate.getId(), 9L);
        assertEquals(0, controller.list(agentId, 9L).getData().size());
    }

    @Test
    void crossWorkspaceAccessIsForbidden() {
        long agentId = createAgent(9L);
        aiworkerException error = assertThrows(aiworkerException.class,
                () -> controller.list(agentId, 10L));
        assertEquals(403, error.getCode());
    }

    @Test
    void unknownAgentIsNotFound() {
        aiworkerException error = assertThrows(aiworkerException.class,
                () -> controller.list(999999L, 9L));
        assertNotEquals(403, error.getCode());
    }

    private long createAgent(long workspaceId) {
        AgentEntity agent = new AgentEntity();
        agent.setName("gate-test-" + java.util.UUID.randomUUID());
        agent.setAgentType("react");
        agent.setWorkspaceId(workspaceId);
        agent.setEnabled(true);
        agents.insert(agent);
        return agent.getId();
    }

    private static AgentQualityGateService.GateDefinition definition(String name) {
        return new AgentQualityGateService.GateDefinition(name, "command", "after_execution",
                "fail", "run", "mvn -q test", 60, true, 0);
    }
}
