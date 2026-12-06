package com.aiworker.agent.quality;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.service.ModelConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class AgentCapabilityCatalogServiceTest {

    private final AgentMapper agents = mock(AgentMapper.class);
    private final AgentQualityGateService gates = mock(AgentQualityGateService.class);
    private final ModelConfigService models = mock(ModelConfigService.class);
    private AgentCapabilityCatalogService service;

    @BeforeEach
    void setUp() {
        service = new AgentCapabilityCatalogService(agents, gates, models);
    }

    @Test
    void catalogListsThinkingLevelsAndEffectiveModel() {
        AgentEntity agent = agent(9L, 1L, "builder", "react", null, "high");
        when(agents.selectOne(any())).thenReturn(agent);
        when(gates.list(1L, 9L)).thenReturn(List.of());
        ModelConfigEntity fallback = new ModelConfigEntity();
        fallback.setModelName("qwen-max");
        when(models.getDefaultModel()).thenReturn(fallback);

        AgentCapabilityCatalogService.CapabilityCatalog catalog = service.catalog(1L, 9L);

        assertEquals("react", catalog.agentType());
        assertNull(catalog.modelName());
        assertEquals("qwen-max", catalog.effectiveModel());
        assertEquals("high", catalog.defaultThinkingLevel());
        assertEquals(List.of("off", "low", "medium", "high", "max"), catalog.thinkingLevels());
        assertEquals(List.of("after_execution", "before_publish"), catalog.stages());
        assertEquals(0, catalog.enabledGateCount());
    }

    @Test
    void catalogCountsOnlyEnabledGates() {
        AgentEntity agent = agent(9L, 1L, "builder", "react", "qwen-plus", "low");
        when(agents.selectOne(any())).thenReturn(agent);
        when(gates.list(1L, 9L)).thenReturn(List.of(
                gate(1L, true), gate(2L, true), gate(3L, false)));

        AgentCapabilityCatalogService.CapabilityCatalog catalog = service.catalog(1L, 9L);

        assertEquals("qwen-plus", catalog.effectiveModel());
        assertEquals("low", catalog.defaultThinkingLevel());
        assertEquals(2, catalog.enabledGateCount());
        verify(models, never()).getDefaultModel();
    }

    @Test
    void crossWorkspaceAgentIsNotFound() {
        when(agents.selectOne(any())).thenReturn(null);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.catalog(42L, 99L));

        assertTrue(error.getMessage().contains("agent not found"));
        assertTrue(error.getMessage().contains("agentId=42"));
        assertTrue(error.getMessage().contains("workspaceId=99"));
        verify(gates, never()).list(anyLong(), anyLong());
        verify(models, never()).getDefaultModel();
    }

    private static AgentEntity agent(long id, long workspaceId, String name, String agentType,
                                     String modelName, String thinking) {
        AgentEntity agent = new AgentEntity();
        agent.setId(id);
        agent.setWorkspaceId(workspaceId);
        agent.setName(name);
        agent.setAgentType(agentType);
        agent.setModelName(modelName);
        agent.setDefaultThinkingLevel(thinking);
        return agent;
    }

    private static AgentQualityGateEntity gate(long id, boolean enabled) {
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(id);
        gate.setEnabled(enabled);
        return gate;
    }
}
