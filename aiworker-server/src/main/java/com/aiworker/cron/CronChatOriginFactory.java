package com.aiworker.cron;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import com.aiworker.agent.context.ChannelTarget;
import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.cron.model.CronJobEntity;
import com.aiworker.cron.model.DeliveryConfig;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * RFC-063r §2.2: factory that builds a {@link ChatOrigin} for a cron-triggered
 * agent invocation. Lives in {@code com.aiworker.cron} so the dependency arrow
 * points {@code cron → agent} only — symmetric with
 * {@code ChannelChatOriginFactory} in {@code com.aiworker.channel}.
 *
 * <p>workspaceId is reverse-resolved from {@code agent.workspaceId} (with the
 * legacy {@code 1L} fallback to keep behavior identical to
 * {@code CronJobService.executeJob}). workspaceBasePath is intentionally not
 * persisted — the value is derived at run time from the agent's workspace
 * configuration, matching the previous {@code ToolExecutionContext.workspaceBasePath()}
 * semantics.
 */
@Component
@RequiredArgsConstructor
public class CronChatOriginFactory {

    private final AgentMapper agentMapper;

    public ChatOrigin from(CronJobEntity job, String conversationId) {
        AgentEntity agent = job.getAgentId() != null ? agentMapper.selectById(job.getAgentId()) : null;
        Long workspaceId = WorkspaceDefaults.orDefault(agent != null ? agent.getWorkspaceId() : null);

        DeliveryConfig dc = job.getDeliveryConfig();
        ChannelTarget target = dc != null ? dc.toChannelTarget() : null;

        return ChatOrigin.cron(conversationId, workspaceId, /* workspaceBasePath */ null,
                job.getChannelId(), target);
    }
}
