package com.aiworker.requirement;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.pr.PullRequestSpec;
import com.aiworker.codeproject.pr.PullRequestStatus;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.requirement.model.RequirementDeliveryEntity;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.requirement.repository.RequirementDeliveryMapper;
import com.aiworker.requirement.repository.RequirementMapper;
import com.aiworker.workflow.quality.RunDeliveryPort;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 需求的多仓库交付：每个仓库一条交付记录，PR/MR 创建后跟踪合入状态；
 * 所有交付都合入时原子完成需求。
 */
@Service
public class RequirementDeliveryService implements RunDeliveryPort {

    private final RequirementService requirements;
    private final RequirementMapper requirementMapper;
    private final RequirementDeliveryMapper deliveries;
    private final CodeProjectMapper projects;
    private final BusinessDomainMapper domains;
    private final PullRequestProviderFactory providers;
    private final com.aiworker.security.credentials.CredentialResolver credentials;

    public RequirementDeliveryService(RequirementService requirements,
                                      RequirementMapper requirementMapper,
                                      RequirementDeliveryMapper deliveries,
                                      CodeProjectMapper projects,
                                      BusinessDomainMapper domains,
                                      PullRequestProviderFactory providers,
                                      com.aiworker.security.credentials.CredentialResolver credentials) {
        this.requirements = requirements;
        this.requirementMapper = requirementMapper;
        this.deliveries = deliveries;
        this.projects = projects;
        this.domains = domains;
        this.providers = providers;
        this.credentials = credentials;
    }

    public record DeliveryRequest(Long projectId, String sourceBranch, String targetBranch,
                                  String title, String description, Long workflowRunId) {
    }

    public record SyncResult(int total, int merged, int failed, String requirementStatus) {
    }

    @Transactional
    public RequirementDeliveryEntity open(long workspaceId, long requirementId,
                                          DeliveryRequest request, Long actorId, boolean admin) {
        RequirementEntity requirement = requirements.require(workspaceId, requirementId);
        requirements.requireManage(requirement, actorId, admin);
        String requirementStatus = normalize(requirement.getStatus());
        if ("completed".equals(requirementStatus) || "cancelled".equals(requirementStatus)) {
            throw new aiworkerException(409, "requirement is " + requirementStatus
                    + ": requirementId=" + requirementId + ", workspaceId=" + workspaceId);
        }
        if (request.projectId() == null) {
            throw new aiworkerException(400, "projectId is required: requirementId=" + requirementId
                    + ", workspaceId=" + workspaceId);
        }
        CodeProjectEntity project = projects.selectById(request.projectId());
        if (project == null || Integer.valueOf(1).equals(project.getDeleted())) {
            throw projectNotFound(request.projectId(), workspaceId);
        }
        BusinessDomainEntity domain = project.getBusinessDomainId() == null
                ? null : domains.selectById(project.getBusinessDomainId());
        if (domain == null || domain.getWorkspaceId() == null || domain.getWorkspaceId() != workspaceId) {
            throw projectNotFound(request.projectId(), workspaceId);
        }
        PullRequestProvider provider = providers.resolve(project);
        if (provider == null) {
            throw new aiworkerException(400, "no pull request provider for code project: projectId="
                    + project.getId() + ", provider=" + project.getProvider());
        }
        RequirementDeliveryEntity existing = find(workspaceId, requirementId, project.getId());
        if (existing != null) {
            throw new aiworkerException(409, "delivery already exists: requirementId=" + requirementId
                    + ", projectId=" + project.getId() + ", deliveryId=" + existing.getId());
        }

        String sourceBranch = requireText(request.sourceBranch(), "sourceBranch", requirementId);
        String targetBranch = requireText(request.targetBranch(), "targetBranch", requirementId);
        String title = request.title() == null || request.title().isBlank()
                ? requirement.getTitle() : request.title().trim();

        PullRequestResult result = provider.create(project,
                new PullRequestSpec(sourceBranch, targetBranch, title, request.description()),
                token(workspaceId, project.getId()));
        if (result == null || !result.success()) {
            throw new aiworkerException(502, "pull request creation failed: requirementId=" + requirementId
                    + ", projectId=" + project.getId()
                    + ", error=" + (result == null ? "no result" : result.error()));
        }

        LocalDateTime now = LocalDateTime.now();
        RequirementDeliveryEntity delivery = new RequirementDeliveryEntity();
        delivery.setWorkspaceId(workspaceId);
        delivery.setRequirementId(requirementId);
        delivery.setProjectId(project.getId());
        delivery.setRepoUrl(project.getRepoUrl());
        delivery.setProvider(normalize(project.getProvider()));
        delivery.setProviderProjectRef(project.getProviderProjectRef());
        delivery.setSourceBranch(sourceBranch);
        delivery.setTargetBranch(targetBranch);
        delivery.setPrNumber(result.number());
        delivery.setPrUrl(result.url());
        delivery.setState("open");
        delivery.setWorkflowRunId(request.workflowRunId());
        delivery.setCreateTime(now);
        delivery.setUpdateTime(now);
        try {
            deliveries.insert(delivery);
        } catch (DuplicateKeyException race) {
            throw new aiworkerException(409, "delivery already exists: requirementId=" + requirementId
                    + ", projectId=" + project.getId());
        }

        if ("open".equals(requirementStatus)) {
            requirement.setStatus("delivering");
            requirement.setUpdateTime(now);
            requirementMapper.updateById(requirement);
        }
        return delivery;
    }

    @Transactional
    public SyncResult sync(long workspaceId, long requirementId) {
        RequirementEntity requirement = requirements.require(workspaceId, requirementId);
        List<RequirementDeliveryEntity> rows = deliveries.selectList(
                new LambdaQueryWrapper<RequirementDeliveryEntity>()
                        .eq(RequirementDeliveryEntity::getWorkspaceId, workspaceId)
                        .eq(RequirementDeliveryEntity::getRequirementId, requirementId)
                        .orderByAsc(RequirementDeliveryEntity::getId));

        int merged = 0;
        int failed = 0;
        for (RequirementDeliveryEntity row : rows) {
            if (row.getPrNumber() != null && !"merged".equals(normalize(row.getState()))) {
                CodeProjectEntity project = projects.selectById(row.getProjectId());
                PullRequestProvider provider = project == null ? null : providers.resolve(project);
                if (provider == null) {
                    failed++;
                } else {
                    String token = token(workspaceId, project.getId());
                    PullRequestStatus status = provider.status(project, row.getPrNumber(), token);
                    if (status == null || status.error() != null) {
                        failed++;
                    } else {
                        LocalDateTime now = LocalDateTime.now();
                        String newState = status.merged() ? "merged"
                                : "closed".equals(normalize(status.state())) ? "closed" : "open";
                        row.setState(newState);
                        row.setLastSyncedAt(now);
                        row.setUpdateTime(now);
                        if (status.merged() && row.getMergedAt() == null) {
                            row.setMergedAt(now);
                        }
                        deliveries.updateById(row);
                    }
                }
            }
            if ("merged".equals(normalize(row.getState()))) {
                merged++;
            }
        }

        String requirementStatus = normalize(requirement.getStatus());
        int total = rows.size();
        if (total > 0 && merged == total
                && !"cancelled".equals(requirementStatus) && !"completed".equals(requirementStatus)) {
            LocalDateTime now = LocalDateTime.now();
            requirement.setStatus("completed");
            requirement.setCompletedAt(now);
            requirement.setUpdateTime(now);
            requirementMapper.updateById(requirement);
            requirementStatus = "completed";
        }
        return new SyncResult(total, merged, failed, requirementStatus);
    }

    @Override
    public List<DeliveryState> deliveriesForRun(long workspaceId, long runId) {
        return deliveries.selectList(new LambdaQueryWrapper<RequirementDeliveryEntity>()
                        .eq(RequirementDeliveryEntity::getWorkspaceId, workspaceId)
                        .eq(RequirementDeliveryEntity::getWorkflowRunId, runId)
                        .orderByAsc(RequirementDeliveryEntity::getId))
                .stream()
                .map(row -> new DeliveryState(row.getId(), row.getProvider(), row.getPrNumber(),
                        row.getState(), "merged".equals(normalize(row.getState()))))
                .toList();
    }

    public List<RequirementDeliveryEntity> list(long workspaceId, long requirementId) {
        requirements.require(workspaceId, requirementId);
        return deliveries.selectList(new LambdaQueryWrapper<RequirementDeliveryEntity>()
                .eq(RequirementDeliveryEntity::getWorkspaceId, workspaceId)
                .eq(RequirementDeliveryEntity::getRequirementId, requirementId)
                .orderByAsc(RequirementDeliveryEntity::getId));
    }

    private RequirementDeliveryEntity find(long workspaceId, long requirementId, long projectId) {
        return deliveries.selectOne(new LambdaQueryWrapper<RequirementDeliveryEntity>()
                .eq(RequirementDeliveryEntity::getWorkspaceId, workspaceId)
                .eq(RequirementDeliveryEntity::getRequirementId, requirementId)
                .eq(RequirementDeliveryEntity::getProjectId, projectId));
    }

    private static aiworkerException projectNotFound(Long projectId, long workspaceId) {
        return new aiworkerException(404, "code project not found: projectId=" + projectId
                + ", workspaceId=" + workspaceId);
    }

    private String token(long workspaceId, long projectId) {
        String token = credentials.prToken(workspaceId, projectId);
        return token == null ? "" : token;
    }

    private static String requireText(String value, String field, long requirementId) {
        if (value == null || value.isBlank()) {
            throw new aiworkerException(400, field + " is required: requirementId=" + requirementId);
        }
        return value.trim();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
