package com.aiworker.agent.service;

import com.aiworker.agent.AgentService;
import com.aiworker.agent.binding.model.AgentSkillBinding;
import com.aiworker.approval.grant.WorkspaceLookupCache;
import com.aiworker.agent.binding.model.AgentWikiKbBinding;
import com.aiworker.agent.binding.repository.AgentSkillBindingMapper;
import com.aiworker.agent.binding.repository.AgentWikiKbBindingMapper;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.channel.model.ChannelEntity;
import com.aiworker.channel.repository.ChannelMapper;
import com.aiworker.cron.model.CronJobEntity;
import com.aiworker.cron.repository.CronJobMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.ChatUploadLocationResolver;
import com.aiworker.workspace.core.service.WorkspaceService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Moves an existing agent to another workspace.
 *
 * <p>The workspace id is the tenant boundary for agents, so a rebind is more
 * than a column update. This service keeps the cut-over in one transaction and
 * handles the relationships that would otherwise become cross-tenant:
 * <ul>
 *   <li>conversations, cron jobs and channels follow the agent to the target
 *       workspace (their workspace-scoped list/CRUD views must keep seeing them);</li>
 *   <li>skill and knowledge-base bindings are workspace-owned and are cleared
 *       rather than left dangling across the boundary — the UI reopens the
 *       pickers against the target workspace after the move;</li>
 *   <li>an absolute {@code workspace_base_path} that used to point inside the
 *       source workspace is rewritten as a relative path, so it keeps pointing
 *       at the equivalent subdirectory under the target workspace.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentWorkspaceRebindService {

    private final AgentMapper agentMapper;
    private final AgentService agentService;
    private final WorkspaceService workspaceService;
    private final ConversationMapper conversationMapper;
    private final ChatUploadLocationResolver chatUploadLocationResolver;
    private final WorkspaceLookupCache workspaceLookupCache;
    private final CronJobMapper cronJobMapper;
    private final ChannelMapper channelMapper;
    private final AgentSkillBindingMapper skillBindingMapper;
    private final AgentWikiKbBindingMapper kbBindingMapper;

    @Transactional
    public AgentEntity rebind(AgentEntity existing, AgentEntity candidate) {
        long sourceWorkspaceId = normalize(existing.getWorkspaceId());
        long targetWorkspaceId = normalize(candidate.getWorkspaceId());
        if (sourceWorkspaceId == targetWorkspaceId) {
            return agentService.updateAgent(candidate);
        }

        WorkspaceEntity sourceWorkspace = workspaceService.getById(sourceWorkspaceId);
        WorkspaceEntity targetWorkspace = workspaceService.getById(targetWorkspaceId);

        requireUniqueName(candidate, targetWorkspaceId);
        requireCronNameAvailable(candidate.getId(), sourceWorkspaceId, targetWorkspaceId);

        candidate.setWorkspaceId(targetWorkspaceId);
        candidate.setWorkspaceBasePath(
                adaptBasePath(candidate.getWorkspaceBasePath(), sourceWorkspace, targetWorkspace));
        // Workspace-owned capabilities cannot survive a tenant change. The
        // opt-out flags make the "no bindings at all" state explicit instead of
        // silently falling back to the target workspace's global defaults.
        candidate.setPrimaryKbId(null);
        candidate.setSkillsDisabled(true);
        candidate.setWikiDisabled(true);

        moveConversations(candidate.getId(), sourceWorkspaceId, targetWorkspaceId);
        moveCronJobs(candidate.getId(), sourceWorkspaceId, targetWorkspaceId);
        moveChannels(candidate.getId(), sourceWorkspaceId, targetWorkspaceId);
        clearWorkspaceOwnedBindings(candidate.getId());

        AgentEntity updated = agentService.updateAgent(candidate);
        log.info("Agent {} moved from workspace {} to {}", updated.getId(),
                sourceWorkspaceId, targetWorkspaceId);
        return updated;
    }

    private void requireUniqueName(AgentEntity agent, long workspaceId) {
        String name = agent.getName();
        if (name == null || name.isBlank()) {
            throw new aiworkerException("err.agent.name_required", 400, "Agent 名称不能为空");
        }
        Long count = agentMapper.selectCount(new LambdaQueryWrapper<AgentEntity>()
                .eq(AgentEntity::getWorkspaceId, workspaceId)
                .eq(AgentEntity::getName, name)
                .ne(AgentEntity::getId, agent.getId()));
        if (count != null && count > 0) {
            throw new aiworkerException("err.agent.duplicate_name", 409,
                    "工作区内已存在同名 Agent: " + name);
        }
    }

    /**
     * {@code uk_cron_job_workspace_agent_name} is keyed by workspace; moving
     * jobs into a workspace that already has a same-named job for this agent
     * would surface as an opaque DB constraint error.
     */
    private void requireCronNameAvailable(Long agentId, long sourceWorkspaceId, long targetWorkspaceId) {
        List<CronJobEntity> jobs = cronJobMapper.selectList(new LambdaQueryWrapper<CronJobEntity>()
                .eq(CronJobEntity::getAgentId, agentId)
                .eq(CronJobEntity::getWorkspaceId, sourceWorkspaceId));
        Set<String> names = jobs.stream()
                .map(CronJobEntity::getName)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        for (String name : names) {
            Long count = cronJobMapper.selectCount(new LambdaQueryWrapper<CronJobEntity>()
                    .eq(CronJobEntity::getAgentId, agentId)
                    .eq(CronJobEntity::getWorkspaceId, targetWorkspaceId)
                    .eq(CronJobEntity::getName, name));
            if (count != null && count > 0) {
                throw new aiworkerException("err.agent.workspace_rebind_cron_conflict", 409,
                        "目标工作区已存在同名定时任务: " + name);
            }
        }
    }

    private void moveConversations(Long agentId, long sourceWorkspaceId, long targetWorkspaceId) {
        LambdaQueryWrapper<ConversationEntity> query = new LambdaQueryWrapper<ConversationEntity>()
                .eq(ConversationEntity::getAgentId, agentId)
                .eq(ConversationEntity::getWorkspaceId, sourceWorkspaceId)
                .select(ConversationEntity::getConversationId);
        Set<String> conversationIds = conversationMapper.selectList(query).stream()
                .map(ConversationEntity::getConversationId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        // Both caches assume conversation→workspace is immutable; evict before
        // the DB cut-over so the next lookup reloads the new workspace.
        chatUploadLocationResolver.invalidateConversations(conversationIds);
        workspaceLookupCache.invalidateAll(conversationIds);

        conversationMapper.update(null, new LambdaUpdateWrapper<ConversationEntity>()
                .eq(ConversationEntity::getAgentId, agentId)
                .eq(ConversationEntity::getWorkspaceId, sourceWorkspaceId)
                .set(ConversationEntity::getWorkspaceId, targetWorkspaceId));
    }

    private void moveCronJobs(Long agentId, long sourceWorkspaceId, long targetWorkspaceId) {
        cronJobMapper.update(null, new LambdaUpdateWrapper<CronJobEntity>()
                .eq(CronJobEntity::getAgentId, agentId)
                .eq(CronJobEntity::getWorkspaceId, sourceWorkspaceId)
                .set(CronJobEntity::getWorkspaceId, targetWorkspaceId));
    }

    private void moveChannels(Long agentId, long sourceWorkspaceId, long targetWorkspaceId) {
        channelMapper.update(null, new LambdaUpdateWrapper<ChannelEntity>()
                .eq(ChannelEntity::getAgentId, agentId)
                .eq(ChannelEntity::getWorkspaceId, sourceWorkspaceId)
                .set(ChannelEntity::getWorkspaceId, targetWorkspaceId));
    }

    private void clearWorkspaceOwnedBindings(Long agentId) {
        skillBindingMapper.delete(new LambdaQueryWrapper<AgentSkillBinding>()
                .eq(AgentSkillBinding::getAgentId, agentId));
        kbBindingMapper.delete(new LambdaQueryWrapper<AgentWikiKbBinding>()
                .eq(AgentWikiKbBinding::getAgentId, agentId));
    }

    /**
     * Keep an absolute override meaningful after the workspace root changes:
     * paths under the old root become relative paths under the new root; paths
     * already under the new root are left alone; anything else is dropped so
     * the runtime falls back to the target workspace instead of an alien path.
     */
    private String adaptBasePath(String override, WorkspaceEntity sourceWorkspace,
                                 WorkspaceEntity targetWorkspace) {
        if (!StringUtils.hasText(override)) {
            return override;
        }
        Path overridePath;
        try {
            overridePath = Paths.get(override);
        } catch (InvalidPathException e) {
            return null;
        }
        if (!overridePath.isAbsolute()) {
            return override;
        }
        Path absolute = overridePath.toAbsolutePath().normalize();
        Path targetRoot = toRoot(targetWorkspace.getBasePath());
        if (targetRoot != null && absolute.startsWith(targetRoot)) {
            return override;
        }
        Path sourceRoot = toRoot(sourceWorkspace.getBasePath());
        if (sourceRoot == null || !absolute.startsWith(sourceRoot)) {
            return null;
        }
        String relative = sourceRoot.relativize(absolute).toString();
        return relative.isEmpty() ? null : relative;
    }

    private Path toRoot(String basePath) {
        if (!StringUtils.hasText(basePath)) {
            return null;
        }
        try {
            return Paths.get(basePath).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private long normalize(Long workspaceId) {
        return WorkspaceDefaults.orDefault(workspaceId);
    }
}
