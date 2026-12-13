package com.aiworker.codeproject.api;

import com.aiworker.codeproject.model.CodeProjectEntity;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Read model for code projects. Never carries the encrypted or plaintext token.
 */
@Data
public class CodeProjectView {

    private Long id;
    private Long businessDomainId;
    private String name;
    private String slug;
    private Boolean isDefault;
    private String localPath;
    private String repoUrl;
    private String vcs;
    private String defaultBranch;
    private String sourceBranch;
    private String integrateBranch;
    private String targetBranch;
    private String provider;
    private String providerApiBase;
    private String providerProjectRef;
    private String gitUsername;
    private String gitTokenMasked;
    private Boolean gitCredentialConfigured;
    private String buildSystem;
    private String buildCommand;
    private String testCommand;
    private String toolchainHome;
    private String javaHome;
    private String nodeHome;
    private String envJson;
    private Integer timeoutSecs;
    private Integer enabled;
    private Integer deleted;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public static CodeProjectView of(CodeProjectEntity entity, String maskedToken) {
        CodeProjectView view = new CodeProjectView();
        view.id = entity.getId();
        view.businessDomainId = entity.getBusinessDomainId();
        view.name = entity.getName();
        view.slug = entity.getSlug();
        view.isDefault = entity.getIsDefault();
        view.localPath = entity.getLocalPath();
        view.repoUrl = entity.getRepoUrl();
        view.vcs = entity.getVcs();
        view.defaultBranch = entity.getDefaultBranch();
        view.sourceBranch = entity.getSourceBranch();
        view.integrateBranch = entity.getIntegrateBranch();
        view.targetBranch = entity.getTargetBranch();
        view.provider = entity.getProvider();
        view.providerApiBase = entity.getProviderApiBase();
        view.providerProjectRef = entity.getProviderProjectRef();
        view.gitUsername = entity.getGitUsername();
        view.gitTokenMasked = maskedToken;
        view.gitCredentialConfigured = maskedToken != null && !maskedToken.isBlank();
        view.buildSystem = entity.getBuildSystem();
        view.buildCommand = entity.getBuildCommand();
        view.testCommand = entity.getTestCommand();
        view.toolchainHome = entity.getToolchainHome();
        view.javaHome = entity.getJavaHome();
        view.nodeHome = entity.getNodeHome();
        view.envJson = entity.getEnvJson();
        view.timeoutSecs = entity.getTimeoutSecs();
        view.enabled = entity.getEnabled();
        view.deleted = entity.getDeleted();
        view.createTime = entity.getCreateTime();
        view.updateTime = entity.getUpdateTime();
        return view;
    }
}
