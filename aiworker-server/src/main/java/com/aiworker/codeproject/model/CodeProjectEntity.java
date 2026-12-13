package com.aiworker.codeproject.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 业务域下的代码项目档案：取代原先的全局单一仓库/工具链假设。
 * <p>
 * 字段语义（解析优先级：项目 slug → 域默认项目 → 可读错误）：
 * <ul>
 *   <li>{@code localPath} — 服务端可见的工作副本目录；</li>
 *   <li>{@code vcs} — {@code git} / {@code none}；</li>
 *   <li>{@code provider} — {@code gitlab} / {@code github} / {@code gitea} / {@code none}；</li>
 *   <li>{@code buildSystem} — {@code maven} / {@code gradle} / {@code npm} / {@code pnpm} / {@code yarn} / {@code dotnet} / {@code custom} / {@code none}；</li>
 *   <li>{@code buildCommand} / {@code testCommand} — 自定义命令模板，支持
 *       {@code {repo}} / {@code {module}} / {@code {action}} 占位；</li>
 *   <li>{@code envJson} — 额外环境变量键值（JSON 对象字符串）。</li>
 * </ul>
 */
@Data
@TableName("aiworker_code_project")
public class CodeProjectEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 归属业务域（aiworker_business_domain.id） */
    private Long businessDomainId;

    private String name;

    /** 工具引用名；同一业务域内唯一 */
    private String slug;

    /** 该域的默认项目（每域建议仅一条） */
    private Boolean isDefault;

    /** 服务端工作副本目录 */
    private String localPath;

    /** 远端仓库地址 */
    private String repoUrl;

    /** git / none */
    private String vcs;

    /** 取代写死的 dev */
    private String defaultBranch;

    /** LoopForge 风格分支策略：需求分支的源分支，如 prd / main */
    private String sourceBranch;

    /** LoopForge 风格分支策略：集成/测试分支，如 dev / test / uat */
    private String integrateBranch;

    /** LoopForge 风格分支策略：最终目标分支，如 prd / main */
    private String targetBranch;

    /** gitlab / github / gitea / none */
    private String provider;

    /** 托管平台 API 根地址，例如 https://gitlab.example.com */
    private String providerApiBase;

    /** 平台侧项目标识：数字 id 或 group/repo */
    private String providerProjectRef;

    /** 仓库登录名（明文，可回显） */
    private String gitUsername;

    /** 仓库凭证密文（AES hex，永不通过接口返回） */
    private String gitTokenCipher;

    /**
     * 仅用于写入的明文 token：不落库、不序列化返回。
     * null = 保持原值，空串 = 清除，掩码值 = 未修改。
     */
    @TableField(exist = false)
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String gitToken;

    /** maven / gradle / npm / pnpm / yarn / dotnet / custom / none */
    private String buildSystem;

    private String buildCommand;

    private String testCommand;

    /** 工具链根目录（如 Maven 安装目录） */
    private String toolchainHome;

    private String javaHome;

    private String nodeHome;

    /** 额外环境变量（JSON 对象） */
    private String envJson;

    /** 单次构建/检查超时秒数 */
    private Integer timeoutSecs;

    private Integer enabled;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
