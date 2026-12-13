package com.aiworker.security.credentials;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/** Reads project credentials from the database, decrypting them on demand. */
@Component
@RequiredArgsConstructor
public class DbProjectCredentialSource implements ProjectCredentialSource {

    private final CodeProjectMapper projects;
    private final BusinessDomainMapper domains;
    private final CredentialCipher cipher;

    @Override
    public ProjectCredential byProjectId(long workspaceId, long projectId) {
        return credential(projects.selectById(projectId), workspaceId);
    }

    @Override
    public ProjectCredential byRepoUrl(long workspaceId, String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) return null;
        List<BusinessDomainEntity> workspaceDomains = domains.selectList(
                new LambdaQueryWrapper<BusinessDomainEntity>()
                        .eq(BusinessDomainEntity::getWorkspaceId, workspaceId));
        if (workspaceDomains == null || workspaceDomains.isEmpty()) return null;
        List<Long> domainIds = workspaceDomains.stream()
                .map(BusinessDomainEntity::getId)
                .filter(Objects::nonNull)
                .toList();
        if (domainIds.isEmpty()) return null;
        CodeProjectEntity project = projects.selectOne(new LambdaQueryWrapper<CodeProjectEntity>()
                .in(CodeProjectEntity::getBusinessDomainId, domainIds)
                .eq(CodeProjectEntity::getRepoUrl, repoUrl)
                .eq(CodeProjectEntity::getDeleted, 0)
                .last("LIMIT 1"));
        return credential(project, workspaceId);
    }

    private ProjectCredential credential(CodeProjectEntity project, long workspaceId) {
        if (project == null || Integer.valueOf(1).equals(project.getDeleted())
                || !domainInWorkspace(project.getBusinessDomainId(), workspaceId)) {
            return null;
        }
        String token = cipher.decrypt(project.getGitTokenCipher());
        if (token == null || token.isBlank()) return null;
        return new ProjectCredential(project.getId(), project.getGitUsername(), token);
    }

    private boolean domainInWorkspace(Long businessDomainId, long workspaceId) {
        BusinessDomainEntity domain = businessDomainId == null ? null : domains.selectById(businessDomainId);
        return domain != null && domain.getWorkspaceId() != null && domain.getWorkspaceId() == workspaceId;
    }
}
