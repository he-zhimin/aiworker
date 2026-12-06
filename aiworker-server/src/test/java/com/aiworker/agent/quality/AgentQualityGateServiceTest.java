package com.aiworker.agent.quality;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.quality.repository.AgentQualityGateMapper;
import com.aiworker.agent.repository.AgentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AgentQualityGateServiceTest {

    private final AgentQualityGateMapper gates = mock(AgentQualityGateMapper.class);
    private final AgentMapper agents = mock(AgentMapper.class);
    private AgentQualityGateService service;

    @BeforeEach
    void setUp() {
        service = new AgentQualityGateService(gates, agents);
    }

    @Test
    void createRejectsInvalidModeAndMissingCommand() {
        assertThrows(IllegalArgumentException.class, () -> service.create(1L, 9L,
                new AgentQualityGateService.GateDefinition("g", "shell", "after_execution",
                        "fail", "run", "true", 60, true, 0)));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> service.create(1L, 9L, new AgentQualityGateService.GateDefinition("g", "command",
                        "after_execution", "fail", "run", " ", 60, true, 0)));
        assertTrue(missing.getMessage().contains("command"));
        verify(gates, never()).insert(any(AgentQualityGateEntity.class));
    }

    @Test
    void createDefaultsTimeoutAndEnabled() {
        when(gates.insert(any(AgentQualityGateEntity.class))).thenReturn(1);

        AgentQualityGateEntity created = service.create(1L, 9L,
                new AgentQualityGateService.GateDefinition("lint", "command", "after_execution",
                        "fail", "run", "npm test", null, null, null));

        assertEquals(60, created.getTimeoutSecs());
        assertTrue(created.getEnabled());
        assertEquals(0, created.getSortOrder());
        assertEquals(9L, created.getWorkspaceId());
        assertEquals("lint", created.getName());
        assertNotNull(created.getCreateTime());
        verify(gates).insert(created);
    }

    @Test
    void updateRejectsCrossWorkspaceGate() {
        when(gates.selectOne(any())).thenReturn(null);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.update(1L, 10L, 77L, new AgentQualityGateService.GateDefinition("lint",
                        "command", "after_execution", "fail", "run", "npm test", 60, true, 0)));

        assertTrue(error.getMessage().contains("quality gate not found"));
        assertTrue(error.getMessage().contains("77"));
        verify(gates, never()).updateById(any(AgentQualityGateEntity.class));
    }

    @Test
    void deleteRemovesOnlyOwnGate() {
        AgentQualityGateEntity row = gate(5L, 1L, 9L, "lint", "after_execution", true, 0);
        when(gates.selectOne(any())).thenReturn(row);

        service.delete(1L, 9L, 5L);

        verify(gates).deleteById((java.io.Serializable) 5L);
    }

    @Test
    void activeForFiltersByStageAndEnabledAndSorts() {
        when(gates.selectList(any())).thenReturn(List.of(
                gate(3L, 1L, 9L, "third", "after_execution", true, 30),
                gate(1L, 1L, 9L, "first", "after_execution", true, 10),
                gate(2L, 1L, 9L, "disabled", "after_execution", false, 20),
                gate(4L, 1L, 9L, "publish", "before_publish", true, 5)));

        List<AgentQualityGateEntity> active = service.activeFor(1L, 9L, "after_execution");

        assertEquals(List.of("first", "third"), active.stream().map(AgentQualityGateEntity::getName).toList());
    }

    @Test
    void activeForNameResolvesAgentInsideWorkspace() {
        AgentEntity agent = new AgentEntity();
        agent.setId(7L);
        agent.setName("reviewer");
        agent.setWorkspaceId(9L);
        when(agents.selectOne(any())).thenReturn(agent);
        when(gates.selectList(any())).thenReturn(List.of(gate(1L, 7L, 9L, "lint", "before_publish", true, 0)));

        List<AgentQualityGateEntity> active = service.activeForName("reviewer", 9L, "before_publish");

        assertEquals(1, active.size());
        assertEquals("lint", active.get(0).getName());
    }

    @Test
    void activeForNameUnknownAgentIsEmpty() {
        when(agents.selectOne(any())).thenReturn(null);
        assertTrue(service.activeForName("missing", 9L, "after_execution").isEmpty());
        verify(gates, never()).selectList(any());
    }

    @Test
    void findReturnsGateScopedToCallerWorkspace() {
        AgentQualityGateEntity row = gate(5L, 1L, 9L, "lint", "after_execution", true, 0);
        when(gates.selectOne(any())).thenReturn(row);

        assertSame(row, service.find(9L, 5L));

        verify(gates).selectOne(any());
    }

    @Test
    void findCrossWorkspaceReturnsNull() {
        when(gates.selectOne(any())).thenReturn(null);

        assertNull(service.find(10L, 5L));
    }

    private static AgentQualityGateEntity gate(long id, long agentId, long workspaceId, String name,
                                               String stage, boolean enabled, int sortOrder) {
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(id);
        gate.setAgentId(agentId);
        gate.setWorkspaceId(workspaceId);
        gate.setName(name);
        gate.setMode("command");
        gate.setStage(stage);
        gate.setOnFailure("fail");
        gate.setExecutionScope("run");
        gate.setCommandText("true");
        gate.setTimeoutSecs(60);
        gate.setEnabled(enabled);
        gate.setSortOrder(sortOrder);
        return gate;
    }
}
