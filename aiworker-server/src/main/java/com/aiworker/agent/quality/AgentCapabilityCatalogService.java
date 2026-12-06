package com.aiworker.agent.quality;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.service.ModelConfigService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Read-only aggregation of an agent's verification capabilities. Nothing is
 * stored here: executor type, effective model, thinking levels and enabled
 * gate count are all derived from existing tables and only exposed for the
 * caller's workspace.
 */
@Service
public class AgentCapabilityCatalogService {

    public static final List<String> THINKING_LEVELS = List.of("off", "low", "medium", "high", "max");
    public static final List<String> STAGES = List.of("after_execution", "before_publish");

    private final AgentMapper agents;
    private final AgentQualityGateService gates;
    private final ModelConfigService models;

    public AgentCapabilityCatalogService(AgentMapper agents, AgentQualityGateService gates,
                                         ModelConfigService models) {
        this.agents = agents;
        this.gates = gates;
        this.models = models;
    }

    public CapabilityCatalog catalog(long agentId, long workspaceId) {
        if (agentId <= 0) throw new IllegalArgumentException("agentId must be positive: " + agentId);
        if (workspaceId <= 0) throw new IllegalArgumentException("workspaceId must be positive: " + workspaceId);
        AgentEntity agent = agents.selectOne(new LambdaQueryWrapper<AgentEntity>()
                .eq(AgentEntity::getId, agentId)
                .eq(AgentEntity::getWorkspaceId, workspaceId));
        if (agent == null) {
            throw new IllegalArgumentException("agent not found: agentId=" + agentId
                    + ", workspaceId=" + workspaceId);
        }
        long enabledGates = gates.list(agentId, workspaceId).stream()
                .filter(gate -> Boolean.TRUE.equals(gate.getEnabled()))
                .count();
        return new CapabilityCatalog(agent.getAgentType(), blankToNull(agent.getModelName()),
                effectiveModel(agent.getModelName()), blankToNull(agent.getDefaultThinkingLevel()),
                THINKING_LEVELS, enabledGates, STAGES);
    }

    /** An agent without an explicit model inherits the platform default chat model. */
    private String effectiveModel(String configured) {
        String explicit = blankToNull(configured);
        if (explicit != null) return explicit;
        ModelConfigEntity fallback = models.getDefaultModel();
        return fallback == null ? null : blankToNull(fallback.getModelName());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record CapabilityCatalog(String agentType, String modelName, String effectiveModel,
                                    String defaultThinkingLevel, List<String> thinkingLevels,
                                    long enabledGateCount, List<String> stages) {
    }
}
