package com.aiworker.codeproject.service;

import com.aiworker.agent.AgentService;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 代码项目档案服务：增删改查 + 工具侧解析。
 * <p>
 * 解析规则（{@link #resolveForAgent}）：显式 slug → 员工所属业务域的默认项目 →
 * 抛出可读错误。任何情况下都不回落到内置主机/路径——仓库默认配置不含环境事实。
 */
@Slf4j
@Service
public class CodeProjectService {

    private final CodeProjectMapper mapper;
    private final AgentService agentService;
    private final BusinessDomainMapper domains;

    public CodeProjectService(CodeProjectMapper mapper, AgentService agentService,
                              BusinessDomainMapper domains) {
        this.mapper = mapper;
        this.agentService = agentService;
        this.domains = domains;
    }

    /**
     * Resolves a project scoped to the calling workspace. A project in another
     * tenant's business domain is reported as not-found so ids cannot be probed.
     */
    public CodeProjectEntity requireInWorkspace(Long projectId, long workspaceId) {
        CodeProjectEntity project = getById(projectId);
        if (project == null || Integer.valueOf(1).equals(project.getDeleted())
                || !domainInWorkspace(project.getBusinessDomainId(), workspaceId)) {
            throw notFound(projectId, workspaceId);
        }
        return project;
    }

    public void requireDomainInWorkspace(Long businessDomainId, long workspaceId) {
        if (!domainInWorkspace(businessDomainId, workspaceId)) {
            throw new aiworkerException(404, "business domain not found: businessDomainId="
                    + businessDomainId + ", workspaceId=" + workspaceId);
        }
    }

    private boolean domainInWorkspace(Long businessDomainId, long workspaceId) {
        BusinessDomainEntity domain = businessDomainId == null ? null : domains.selectById(businessDomainId);
        return domain != null && domain.getWorkspaceId() != null && domain.getWorkspaceId() == workspaceId;
    }

    private static aiworkerException notFound(Long projectId, long workspaceId) {
        return new aiworkerException(404, "code project not found: projectId=" + projectId
                + ", workspaceId=" + workspaceId);
    }

    public List<CodeProjectEntity> listByDomain(Long businessDomainId) {
        return mapper.selectList(new LambdaQueryWrapper<CodeProjectEntity>()
                .eq(CodeProjectEntity::getBusinessDomainId, businessDomainId)
                .eq(CodeProjectEntity::getDeleted, 0)
                .orderByDesc(CodeProjectEntity::getIsDefault)
                .orderByAsc(CodeProjectEntity::getSlug));
    }

    public CodeProjectEntity findByDomainAndSlug(Long businessDomainId, String slug) {
        return mapper.selectOne(new LambdaQueryWrapper<CodeProjectEntity>()
                .eq(CodeProjectEntity::getBusinessDomainId, businessDomainId)
                .eq(CodeProjectEntity::getSlug, slug)
                .eq(CodeProjectEntity::getDeleted, 0)
                .last("LIMIT 1"));
    }

    public CodeProjectEntity findDefault(Long businessDomainId) {
        return mapper.selectOne(new LambdaQueryWrapper<CodeProjectEntity>()
                .eq(CodeProjectEntity::getBusinessDomainId, businessDomainId)
                .eq(CodeProjectEntity::getIsDefault, true)
                .eq(CodeProjectEntity::getEnabled, 1)
                .eq(CodeProjectEntity::getDeleted, 0)
                .last("LIMIT 1"));
    }

    public CodeProjectEntity getById(Long id) {
        return id == null ? null : mapper.selectById(id);
    }

    @Transactional
    public CodeProjectEntity create(CodeProjectEntity project) {
        validateRequired(project);
        if (findByDomainAndSlug(project.getBusinessDomainId(), project.getSlug()) != null) {
            throw new aiworkerException("业务域 " + project.getBusinessDomainId()
                    + " 下已存在代码项目 slug：" + project.getSlug());
        }
        applyDefaults(project);
        if (Boolean.TRUE.equals(project.getIsDefault())) {
            clearOtherDefaults(project.getBusinessDomainId(), null);
        }
        LocalDateTime now = LocalDateTime.now();
        project.setCreateTime(now);
        project.setUpdateTime(now);
        mapper.insert(project);
        log.info("[code-project] Created project {} (domain={}, buildSystem={}, provider={})",
                project.getSlug(), project.getBusinessDomainId(),
                project.getBuildSystem(), project.getProvider());
        return project;
    }

    /** 部分更新：null 字段保持不变；显式把 isDefault 设为 true 会清掉同域其他默认。 */
    @Transactional
    public CodeProjectEntity update(Long id, CodeProjectEntity patch) {
        CodeProjectEntity existing = getById(id);
        if (existing == null || Integer.valueOf(1).equals(existing.getDeleted())) {
            throw new aiworkerException("代码项目不存在：id=" + id);
        }
        if (patch.getSlug() != null && !patch.getSlug().isBlank()
                && !patch.getSlug().equals(existing.getSlug())) {
            if (findByDomainAndSlug(existing.getBusinessDomainId(), patch.getSlug()) != null) {
                throw new aiworkerException("业务域 " + existing.getBusinessDomainId()
                        + " 下已存在代码项目 slug：" + patch.getSlug());
            }
            existing.setSlug(patch.getSlug());
        }
        if (patch.getName() != null) existing.setName(patch.getName());
        if (patch.getLocalPath() != null) existing.setLocalPath(patch.getLocalPath());
        if (patch.getRepoUrl() != null) existing.setRepoUrl(patch.getRepoUrl());
        if (patch.getVcs() != null) existing.setVcs(patch.getVcs());
        if (patch.getDefaultBranch() != null) existing.setDefaultBranch(patch.getDefaultBranch());
        if (patch.getProvider() != null) existing.setProvider(patch.getProvider());
        if (patch.getProviderApiBase() != null) existing.setProviderApiBase(patch.getProviderApiBase());
        if (patch.getProviderProjectRef() != null) existing.setProviderProjectRef(patch.getProviderProjectRef());
        if (patch.getBuildSystem() != null) existing.setBuildSystem(patch.getBuildSystem());
        if (patch.getBuildCommand() != null) existing.setBuildCommand(patch.getBuildCommand());
        if (patch.getTestCommand() != null) existing.setTestCommand(patch.getTestCommand());
        if (patch.getToolchainHome() != null) existing.setToolchainHome(patch.getToolchainHome());
        if (patch.getJavaHome() != null) existing.setJavaHome(patch.getJavaHome());
        if (patch.getNodeHome() != null) existing.setNodeHome(patch.getNodeHome());
        if (patch.getEnvJson() != null) existing.setEnvJson(patch.getEnvJson());
        if (patch.getTimeoutSecs() != null) existing.setTimeoutSecs(patch.getTimeoutSecs());
        if (patch.getEnabled() != null) existing.setEnabled(patch.getEnabled());
        if (patch.getIsDefault() != null) {
            existing.setIsDefault(patch.getIsDefault());
            if (Boolean.TRUE.equals(patch.getIsDefault())) {
                clearOtherDefaults(existing.getBusinessDomainId(), existing.getId());
            }
        }
        existing.setUpdateTime(LocalDateTime.now());
        // Patch semantics: null means "keep". Clearing a value is done by
        // sending an empty string, which updateById writes through.
        mapper.updateById(existing);
        return existing;
    }

    @Transactional
    public void softDelete(Long id) {
        CodeProjectEntity existing = getById(id);
        if (existing == null) {
            return;
        }
        existing.setDeleted(1);
        existing.setUpdateTime(LocalDateTime.now());
        mapper.updateById(existing);
        log.info("[code-project] Soft-deleted project id={} slug={}", id, existing.getSlug());
    }

    /**
     * 解析员工可用的项目档案。
     *
     * @param agentId     执行员工；null 时无法确定业务域，直接报错
     * @param projectSlug 工具入参 slug；空则取员工所属业务域的默认项目
     */
    public CodeProjectEntity resolveForAgent(Long agentId, String projectSlug) {
        if (agentId == null) {
            throw new aiworkerException("无法解析代码项目：当前会话未绑定员工（缺少 agentId）");
        }
        AgentEntity agent;
        try {
            agent = agentService.getAgent(agentId);
        } catch (Exception e) {
            throw new aiworkerException("无法解析代码项目：加载员工 " + agentId + " 失败（" + e.getMessage() + "）");
        }
        if (agent == null) {
            throw new aiworkerException("无法解析代码项目：员工不存在（id=" + agentId + "）");
        }
        Long domainId = agent.getBusinessDomainId();
        if (domainId == null) {
            throw new aiworkerException("无法解析代码项目：员工「" + agent.getName()
                    + "」未关联业务域，请先在业务域中创建员工或为员工设置 business_domain_id");
        }
        if (projectSlug != null && !projectSlug.isBlank()) {
            CodeProjectEntity project = findByDomainAndSlug(domainId, projectSlug.trim());
            if (project == null) {
                throw new aiworkerException("无法解析代码项目：业务域 " + domainId
                        + " 下不存在 slug=" + projectSlug + " 的项目");
            }
            if (!Integer.valueOf(1).equals(project.getEnabled())) {
                throw new aiworkerException("代码项目 " + project.getSlug() + " 已停用（enabled=0）");
            }
            return project;
        }
        CodeProjectEntity project = findDefault(domainId);
        if (project == null) {
            throw new aiworkerException("无法解析代码项目：业务域 " + domainId
                    + " 未配置默认代码项目（is_default=1），请先创建项目档案或按 slug 指定");
        }
        return project;
    }

    // ==================== 内部 ====================

    private void validateRequired(CodeProjectEntity project) {
        if (project.getBusinessDomainId() == null) {
            throw new aiworkerException("代码项目缺少 businessDomainId");
        }
        if (project.getName() == null || project.getName().isBlank()) {
            throw new aiworkerException("代码项目缺少 name");
        }
        if (project.getSlug() == null || project.getSlug().isBlank()) {
            throw new aiworkerException("代码项目缺少 slug");
        }
        // Slug doubles as the tool-facing identifier; keep it URL/arg friendly.
        if (!project.getSlug().matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
            throw new aiworkerException("代码项目 slug 只能包含字母/数字/._-（最长 64）：" + project.getSlug());
        }
    }

    private void applyDefaults(CodeProjectEntity project) {
        if (project.getIsDefault() == null) project.setIsDefault(false);
        if (project.getVcs() == null || project.getVcs().isBlank()) project.setVcs("git");
        if (project.getProvider() == null || project.getProvider().isBlank()) project.setProvider("none");
        if (project.getBuildSystem() == null || project.getBuildSystem().isBlank()) project.setBuildSystem("none");
        if (project.getTimeoutSecs() == null || project.getTimeoutSecs() <= 0) project.setTimeoutSecs(600);
        if (project.getEnabled() == null) project.setEnabled(1);
        project.setDeleted(0);
    }

    private void clearOtherDefaults(Long businessDomainId, Long keepId) {
        LambdaUpdateWrapper<CodeProjectEntity> wrapper = new LambdaUpdateWrapper<CodeProjectEntity>()
                .eq(CodeProjectEntity::getBusinessDomainId, businessDomainId)
                .eq(CodeProjectEntity::getIsDefault, true)
                .set(CodeProjectEntity::getIsDefault, false);
        if (keepId != null) {
            wrapper.ne(CodeProjectEntity::getId, keepId);
        }
        mapper.update(null, wrapper);
    }
}
