package com.aiworker.requirement;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.requirement.model.RequirementIssueLinkEntity;
import com.aiworker.requirement.repository.RequirementIssueLinkMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 需求聚合服务：创建、查询、对话关联与 GitHub/GitLab Issue 幂等导入。
 *
 * <p>所有读写都按 {@code workspaceId} 隔离；跨租户访问一律返回 not-found，
 * 错误信息带实际 id 便于排查。
 */
@Service
public class RequirementService {

    public static final Set<String> SOURCES = Set.of("manual", "github_issue", "conversation");
    public static final Set<String> STATUSES = Set.of("open", "delivering", "completed", "cancelled");
    private static final Set<String> ISSUE_SOURCES = Set.of("github", "gitlab", "github_issue");

    private final RequirementMapper requirements;
    private final RequirementIssueLinkMapper links;
    private final CodeProjectMapper projects;
    private final BusinessDomainMapper domains;

    public RequirementService(RequirementMapper requirements, RequirementIssueLinkMapper links,
                              CodeProjectMapper projects, BusinessDomainMapper domains) {
        this.requirements = requirements;
        this.links = links;
        this.projects = projects;
        this.domains = domains;
    }

    public record RequirementDraft(String title, String description, Long projectId, String source,
                                   Long conversationId, Long workflowId,
                                   String baseBranch, String workBranch, String repositoryBranches) {
        public RequirementDraft(String title, String description, Long projectId, String source,
                                Long conversationId, Long workflowId) {
            this(title, description, projectId, source, conversationId, workflowId, null, null, null);
        }
    }

    public record IssueImport(String source, String externalId, String url, String title,
                              String description, Long ownerId) {
    }

    @Transactional
    public RequirementEntity create(long workspaceId, Long ownerId, RequirementDraft draft) {
        requireWorkspace(workspaceId);
        String title = requireText(draft.title(), "requirement title", workspaceId);
        String source = normalize(draft.source());
        if (source.isEmpty()) {
            source = "manual";
        }
        if (!SOURCES.contains(source)) {
            throw new aiworkerException(400, "unsupported requirement source: source=" + source);
        }
        if (draft.projectId() != null) {
            requireProjectInWorkspace(draft.projectId(), workspaceId);
        }
        LocalDateTime now = LocalDateTime.now();
        RequirementEntity requirement = new RequirementEntity();
        requirement.setWorkspaceId(workspaceId);
        requirement.setProjectId(draft.projectId());
        requirement.setTitle(title);
        requirement.setDescription(draft.description());
        requirement.setSource(source);
        requirement.setStatus("open");
        requirement.setOwnerId(ownerId);
        requirement.setConversationId(draft.conversationId());
        requirement.setWorkflowId(draft.workflowId());
        requirement.setBaseBranch(draft.baseBranch());
        requirement.setWorkBranch(draft.workBranch());
        requirement.setRepositoryBranches(draft.repositoryBranches());
        requirement.setCreateTime(now);
        requirement.setUpdateTime(now);
        requirement.setDeleted(0);
        requirements.insert(requirement);
        return requirement;
    }

    @Transactional
    public RequirementEntity importIssue(long workspaceId, IssueImport issue) {
        requireWorkspace(workspaceId);
        String source = normalize(issue.source());
        if (!ISSUE_SOURCES.contains(source)) {
            throw new aiworkerException(400, "unsupported issue source: source=" + issue.source());
        }
        if (issue.externalId() == null || issue.externalId().isBlank()) {
            throw new aiworkerException(400, "issue externalId is required: source=" + source
                    + ", workspaceId=" + workspaceId);
        }
        String title = requireText(issue.title(), "issue title", workspaceId);

        RequirementIssueLinkEntity existing = findLink(workspaceId, source, issue.externalId());
        if (existing != null) {
            return require(workspaceId, existing.getRequirementId());
        }

        LocalDateTime now = LocalDateTime.now();
        RequirementEntity requirement = new RequirementEntity();
        requirement.setWorkspaceId(workspaceId);
        requirement.setTitle(title);
        requirement.setDescription(issue.description());
        requirement.setSource("github_issue");
        requirement.setStatus("open");
        requirement.setOwnerId(issue.ownerId());
        requirement.setCreateTime(now);
        requirement.setUpdateTime(now);
        requirement.setDeleted(0);
        requirements.insert(requirement);

        RequirementIssueLinkEntity link = new RequirementIssueLinkEntity();
        link.setWorkspaceId(workspaceId);
        link.setRequirementId(requirement.getId());
        link.setSource(source);
        link.setExternalId(issue.externalId());
        link.setExternalUrl(issue.url());
        link.setSyncStatus("imported");
        link.setLastSyncedAt(now);
        link.setCreateTime(now);
        link.setUpdateTime(now);
        try {
            links.insert(link);
        } catch (DuplicateKeyException race) {
            RequirementIssueLinkEntity winner = findLink(workspaceId, source, issue.externalId());
            if (winner != null) {
                return require(workspaceId, winner.getRequirementId());
            }
            throw race;
        }
        return requirement;
    }

    public RequirementEntity require(long workspaceId, long requirementId) {
        requireWorkspace(workspaceId);
        RequirementEntity requirement = requirements.selectOne(new LambdaQueryWrapper<RequirementEntity>()
                .eq(RequirementEntity::getWorkspaceId, workspaceId)
                .eq(RequirementEntity::getId, requirementId)
                .eq(RequirementEntity::getDeleted, 0));
        if (requirement == null) {
            throw new aiworkerException(404, "requirement not found: requirementId=" + requirementId
                    + ", workspaceId=" + workspaceId);
        }
        return requirement;
    }

    private void requireProjectInWorkspace(Long projectId, long workspaceId) {
        CodeProjectEntity project = projectId == null ? null : projects.selectById(projectId);
        if (project == null || Integer.valueOf(1).equals(project.getDeleted())) {
            throw projectNotFound(projectId, workspaceId);
        }
        BusinessDomainEntity domain = project.getBusinessDomainId() == null
                ? null : domains.selectById(project.getBusinessDomainId());
        if (domain == null || domain.getWorkspaceId() == null || domain.getWorkspaceId() != workspaceId) {
            throw projectNotFound(projectId, workspaceId);
        }
    }

    private static aiworkerException projectNotFound(Long projectId, long workspaceId) {
        return new aiworkerException(404, "code project not found: projectId=" + projectId
                + ", workspaceId=" + workspaceId);
    }

    public void requireManage(RequirementEntity requirement, Long actorId, boolean admin) {
        if (admin) {
            return;
        }
        if (actorId != null && actorId.equals(requirement.getOwnerId())) {
            return;
        }
        throw new aiworkerException(403, "not requirement owner: requirementId=" + requirement.getId()
                + ", ownerId=" + requirement.getOwnerId() + ", actorId=" + actorId);
    }

    @Transactional
    public RequirementEntity linkConversation(long workspaceId, long requirementId, long conversationId) {
        RequirementEntity requirement = require(workspaceId, requirementId);
        Long existing = requirement.getConversationId();
        if (existing != null) {
            if (!existing.equals(conversationId)) {
                throw new aiworkerException(409, "requirement already linked to another conversation:"
                        + " requirementId=" + requirementId
                        + ", conversationId=" + conversationId
                        + ", existingConversationId=" + existing);
            }
            return requirement;
        }
        requirement.setConversationId(conversationId);
        requirement.setUpdateTime(LocalDateTime.now());
        requirements.updateById(requirement);
        return requirement;
    }

    @Transactional
    public RequirementEntity cancel(long workspaceId, long requirementId, Long actorId, boolean admin) {
        RequirementEntity requirement = require(workspaceId, requirementId);
        requireManage(requirement, actorId, admin);
        String status = normalize(requirement.getStatus());
        if ("completed".equals(status)) {
            throw new aiworkerException(409, "completed requirement cannot be cancelled: requirementId="
                    + requirementId + ", workspaceId=" + workspaceId);
        }
        if ("cancelled".equals(status)) {
            return requirement;
        }
        requirement.setStatus("cancelled");
        requirement.setUpdateTime(LocalDateTime.now());
        requirements.updateById(requirement);
        return requirement;
    }

    public List<RequirementEntity> list(long workspaceId, String status) {
        requireWorkspace(workspaceId);
        LambdaQueryWrapper<RequirementEntity> query = new LambdaQueryWrapper<RequirementEntity>()
                .eq(RequirementEntity::getWorkspaceId, workspaceId)
                .eq(RequirementEntity::getDeleted, 0);
        if (status != null && !status.isBlank()) {
            String normalized = normalize(status);
            if (!STATUSES.contains(normalized)) {
                throw new aiworkerException(400, "unsupported requirement status: status=" + status);
            }
            query.eq(RequirementEntity::getStatus, normalized);
        }
        query.orderByDesc(RequirementEntity::getUpdateTime).orderByDesc(RequirementEntity::getId);
        return requirements.selectList(query);
    }

    private RequirementIssueLinkEntity findLink(long workspaceId, String source, String externalId) {
        return links.selectOne(new LambdaQueryWrapper<RequirementIssueLinkEntity>()
                .eq(RequirementIssueLinkEntity::getWorkspaceId, workspaceId)
                .eq(RequirementIssueLinkEntity::getSource, source)
                .eq(RequirementIssueLinkEntity::getExternalId, externalId));
    }

    private static void requireWorkspace(long workspaceId) {
        if (workspaceId <= 0) {
            throw new aiworkerException(400, "workspaceId is required: workspaceId=" + workspaceId);
        }
    }

    private static String requireText(String value, String field, long workspaceId) {
        if (value == null || value.isBlank()) {
            throw new aiworkerException(400, field + " is required: workspaceId=" + workspaceId);
        }
        return value.trim();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
