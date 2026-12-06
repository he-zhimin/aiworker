package com.aiworker.agent.quality;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.quality.repository.AgentQualityGateMapper;
import com.aiworker.agent.repository.AgentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Stores per-agent verification gate definitions. Definitions are scoped by
 * both the owning agent and its workspace so a gate can never leak across
 * tenants; every lookup used by the runtime carries the caller's workspace.
 */
@Service
public class AgentQualityGateService {

    public static final Set<String> MODES = Set.of("command", "manual", "mr");
    public static final Set<String> STAGES = Set.of("after_execution", "before_publish");
    public static final Set<String> ON_FAILURE = Set.of("loop", "reject", "fail", "human");
    public static final Set<String> SCOPES = Set.of("run", "repositories");

    private final AgentQualityGateMapper gates;
    private final AgentMapper agents;

    public AgentQualityGateService(AgentQualityGateMapper gates, AgentMapper agents) {
        this.gates = gates;
        this.agents = agents;
    }

    public List<AgentQualityGateEntity> list(long agentId, long workspaceId) {
        requirePositive(agentId, "agentId");
        requirePositive(workspaceId, "workspaceId");
        return gates.selectList(new LambdaQueryWrapper<AgentQualityGateEntity>()
                .eq(AgentQualityGateEntity::getAgentId, agentId)
                .eq(AgentQualityGateEntity::getWorkspaceId, workspaceId)
                .orderByAsc(AgentQualityGateEntity::getSortOrder)
                .orderByAsc(AgentQualityGateEntity::getId));
    }

    public AgentQualityGateEntity create(long agentId, long workspaceId, GateDefinition definition) {
        requirePositive(agentId, "agentId");
        requirePositive(workspaceId, "workspaceId");
        GateDefinition normalized = validate(definition);
        Instant now = Instant.now();
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(IdWorker.getId());
        gate.setAgentId(agentId);
        gate.setWorkspaceId(workspaceId);
        apply(gate, normalized);
        gate.setCreateTime(now);
        gate.setUpdateTime(now);
        try {
            gates.insert(gate);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("quality gate name already exists: name="
                    + normalized.name() + ", agentId=" + agentId, e);
        }
        return gate;
    }

    public AgentQualityGateEntity update(long agentId, long workspaceId, long gateId, GateDefinition definition) {
        AgentQualityGateEntity gate = requireOwned(agentId, workspaceId, gateId);
        GateDefinition normalized = validate(definition);
        apply(gate, normalized);
        gate.setUpdateTime(Instant.now());
        gates.updateById(gate);
        return gate;
    }

    public void delete(long agentId, long workspaceId, long gateId) {
        requireOwned(agentId, workspaceId, gateId);
        gates.deleteById((java.io.Serializable) gateId);
    }

    public List<AgentQualityGateEntity> activeFor(long agentId, long workspaceId, String stage) {
        if (!STAGES.contains(stage)) {
            throw new IllegalArgumentException("unknown quality gate stage: " + stage);
        }
        return list(agentId, workspaceId).stream()
                .filter(gate -> Boolean.TRUE.equals(gate.getEnabled()))
                .filter(gate -> stage.equals(gate.getStage()))
                .sorted(Comparator.comparingInt((AgentQualityGateEntity gate) ->
                                gate.getSortOrder() == null ? 0 : gate.getSortOrder())
                        .thenComparingLong(gate -> gate.getId() == null ? 0L : gate.getId()))
                .toList();
    }

    public List<AgentQualityGateEntity> activeForName(String agentName, long workspaceId, String stage) {
        if (agentName == null || agentName.isBlank()) return List.of();
        AgentEntity agent = agents.selectOne(new LambdaQueryWrapper<AgentEntity>()
                .eq(AgentEntity::getName, agentName)
                .eq(AgentEntity::getWorkspaceId, workspaceId)
                .last("LIMIT 1"));
        return agent == null ? List.of() : activeFor(agent.getId(), workspaceId, stage);
    }

    /** Gate definition lookup used when settling a manual gate pause; scoped by workspace. */
    public AgentQualityGateEntity find(long workspaceId, long gateId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(gateId, "gateId");
        return gates.selectOne(new LambdaQueryWrapper<AgentQualityGateEntity>()
                .eq(AgentQualityGateEntity::getId, gateId)
                .eq(AgentQualityGateEntity::getWorkspaceId, workspaceId));
    }

    private AgentQualityGateEntity requireOwned(long agentId, long workspaceId, long gateId) {
        requirePositive(agentId, "agentId");
        requirePositive(workspaceId, "workspaceId");
        AgentQualityGateEntity gate = gates.selectOne(new LambdaQueryWrapper<AgentQualityGateEntity>()
                .eq(AgentQualityGateEntity::getId, gateId)
                .eq(AgentQualityGateEntity::getAgentId, agentId)
                .eq(AgentQualityGateEntity::getWorkspaceId, workspaceId));
        if (gate == null) {
            throw new IllegalArgumentException("quality gate not found: gateId=" + gateId
                    + ", agentId=" + agentId + ", workspaceId=" + workspaceId);
        }
        return gate;
    }

    private static GateDefinition validate(GateDefinition in) {
        if (in == null) throw new IllegalArgumentException("quality gate definition is required");
        String name = in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) throw new IllegalArgumentException("quality gate name is required");
        if (name.length() > 128) throw new IllegalArgumentException("quality gate name is too long: " + name);
        if (!MODES.contains(in.mode())) throw new IllegalArgumentException("unknown quality gate mode: " + in.mode());
        if (!STAGES.contains(in.stage())) throw new IllegalArgumentException("unknown quality gate stage: " + in.stage());
        if (!ON_FAILURE.contains(in.onFailure())) throw new IllegalArgumentException("unknown onFailure: " + in.onFailure());
        if (!SCOPES.contains(in.executionScope())) {
            throw new IllegalArgumentException("unknown executionScope: " + in.executionScope());
        }
        String command = in.command() == null ? null : in.command().trim();
        if ("command".equals(in.mode()) && (command == null || command.isEmpty())) {
            throw new IllegalArgumentException("command gate requires a command: name=" + name);
        }
        int timeout = in.timeoutSecs() == null ? 60 : in.timeoutSecs();
        if (timeout <= 0 || timeout > 3600) {
            throw new IllegalArgumentException("quality gate timeout must be within 1..3600: " + timeout);
        }
        return new GateDefinition(name, in.mode(), in.stage(), in.onFailure(), in.executionScope(),
                "command".equals(in.mode()) ? command : null, timeout,
                in.enabled() == null || in.enabled(), in.sortOrder() == null ? 0 : in.sortOrder());
    }

    private static void apply(AgentQualityGateEntity gate, GateDefinition in) {
        gate.setName(in.name());
        gate.setMode(in.mode());
        gate.setStage(in.stage());
        gate.setOnFailure(in.onFailure());
        gate.setExecutionScope(in.executionScope());
        gate.setCommandText(in.command());
        gate.setTimeoutSecs(in.timeoutSecs());
        gate.setEnabled(in.enabled());
        gate.setSortOrder(in.sortOrder());
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive: " + value);
    }

    public record GateDefinition(String name, String mode, String stage, String onFailure,
                                 String executionScope, String command, Integer timeoutSecs,
                                 Boolean enabled, Integer sortOrder) {
    }
}
