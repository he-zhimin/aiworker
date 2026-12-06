package com.aiworker.workflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Component;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.channel.model.ChannelEntity;
import com.aiworker.channel.repository.ChannelMapper;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.repository.SopMapper;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.repository.AgentTeamMapper;
import com.aiworker.workflow.compiler.WorkflowAclPort;

/**
 * Production binding for {@link WorkflowAclPort}. Reads agents from
 * {@code aiworker_agent}, channels from {@code aiworker_channel}, and treats every
 * non-blank {@code employeeId} as a workspace member — until a real
 * "human employee" registry exists in the system, the workflow's
 * {@code employeeId} is interpreted as the agent id of the agent that owns
 * the memory file.
 */
@Component
public class DefaultWorkflowAclPort implements WorkflowAclPort {

    private final AgentMapper agentMapper;
    private final ChannelMapper channelMapper;
    private final AgentTeamMapper teamMapper;
    private final SopMapper sopMapper;

    public DefaultWorkflowAclPort(AgentMapper agentMapper, ChannelMapper channelMapper,
                                  AgentTeamMapper teamMapper, SopMapper sopMapper) {
        this.agentMapper = agentMapper;
        this.channelMapper = channelMapper;
        this.teamMapper = teamMapper;
        this.sopMapper = sopMapper;
    }

    @Override
    public boolean agentExists(long workspaceId, String agentName) {
        if (agentName == null || agentName.isBlank()) return false;
        // Workspace-scoped lookup. Without this clause a workflow in
        // workspace A could reference an agent that lives in workspace B,
        // which would silently bypass the per-workspace ACL the rest of
        // the platform enforces. Reject cross-workspace agent references
        // at publish time so the failure is visible to authors instead of
        // surfacing as a runtime "agent not found".
        Long count = agentMapper.selectCount(new LambdaQueryWrapper<AgentEntity>()
                .eq(AgentEntity::getWorkspaceId, workspaceId)
                .eq(AgentEntity::getName, agentName.trim())
                .eq(AgentEntity::getEnabled, true));
        return count != null && count > 0;
    }

    @Override
    public boolean agentIdExists(long workspaceId, long agentId) {
        AgentEntity row = agentMapper.selectById(agentId);
        return row != null
                && Boolean.TRUE.equals(row.getEnabled())
                && row.getWorkspaceId() != null
                && row.getWorkspaceId() == workspaceId;
    }

    @Override
    public boolean channelAllowed(long workspaceId, String channelName) {
        if (channelName == null || channelName.isBlank()) return false;
        // Same workspace constraint as above: a channel adapter enabled in
        // another workspace should not satisfy this workflow's allowlist.
        Long count = channelMapper.selectCount(new LambdaQueryWrapper<ChannelEntity>()
                .eq(ChannelEntity::getWorkspaceId, workspaceId)
                .eq(ChannelEntity::getChannelType, channelName.trim())
                .eq(ChannelEntity::getEnabled, true));
        return count != null && count > 0;
    }

    @Override
    public boolean teamInWorkspace(long workspaceId, long teamId) {
        AgentTeamEntity team = teamMapper.selectById(teamId);
        return team != null && team.getWorkspaceId() != null && team.getWorkspaceId() == workspaceId
                && "active".equals(team.getStatus());
    }

    @Override
    public boolean sopInWorkspace(long workspaceId, String sopCode) {
        if (sopCode == null || sopCode.isBlank()) return false;
        Long count = sopMapper.selectCount(new LambdaQueryWrapper<SopEntity>()
                .eq(SopEntity::getWorkspaceId, workspaceId)
                .eq(SopEntity::getName, sopCode.trim())
                .eq(SopEntity::getStatus, "published"));
        return count != null && count > 0;
    }

    @Override
    public boolean employeeInWorkspace(long workspaceId, String employeeId) {
        if (employeeId == null || employeeId.isBlank()) return false;
        try {
            long parsed = Long.parseLong(employeeId);
            return agentIdExists(workspaceId, parsed);
        } catch (NumberFormatException e) {
            // Non-numeric employeeId — let the runtime fail loudly rather
            // than silently passing publish-time ACL.
            return false;
        }
    }
}
