package com.aiworker.agent.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 列表项 + 所属工作区名。由跨工作区聚合接口
 * {@code GET /api/v1/agents/all} 返回，用于员工页一次展示所有可见工作区的员工。
 *
 * <p>字段取自 {@link com.aiworker.agent.model.AgentEntity}（拍平），另加
 * {@code workspaceName} 供卡片显示归属；编辑弹窗如需全量字段仍走
 * {@code GET /api/v1/agents/{id}}。
 *
 * @author aiworker Team
 */
@Data
public class AgentWorkspaceVO {

    private Long id;

    /** Agent 名称 */
    private String name;

    /** Agent 描述 */
    private String description;

    /** Agent 类型：react / plan_execute */
    private String agentType;

    /** 系统提示词 */
    private String systemPrompt;

    /** 模型名（per-agent override，空表示全局默认） */
    private String modelName;

    /** 最大迭代次数 */
    private Integer maxIterations;

    /** 是否启用 */
    private Boolean enabled;

    /** 图标（emoji 或 URL） */
    private String icon;

    /** 标签（逗号分隔） */
    private String tags;

    /** 默认思考深度：off / low / medium / high / max */
    private String defaultThinkingLevel;

    /** Agent-level 工作目录覆盖 */
    private String workspaceBasePath;

    /** Agent 的默认知识库 ID */
    private Long primaryKbId;

    /** 技能/工具/知识库显式关闭标志 */
    private Boolean skillsDisabled;
    private Boolean toolsDisabled;
    private Boolean wikiDisabled;

    /** 创建者用户 ID */
    private Long creatorUserId;

    /** 所属工作区 ID */
    private Long workspaceId;

    /** 所属工作区名称（跨工作区聚合时填充） */
    private String workspaceName;

    /** 共享上下文文件数（员工卡片「资料」） */
    private Integer contextFileCount;

    /** 已启用技能绑定数（员工卡片「技能」） */
    private Integer skillCount;

    /** 已启用工具绑定数（员工卡片「工具」） */
    private Integer toolCount;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}