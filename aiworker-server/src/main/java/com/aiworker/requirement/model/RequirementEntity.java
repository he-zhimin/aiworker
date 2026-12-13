package com.aiworker.requirement.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 需求聚合根：一个需求可绑定多个仓库交付，全部合入后自动完成。
 * <p>
 * 状态机：{@code open} → {@code delivering} → {@code completed}；
 * 任意阶段可 {@code cancelled}。所有查询都必须带 {@code workspaceId}。
 */
@Data
@TableName("aiworker_requirement")
public class RequirementEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workspaceId;

    /** 需求所属代码项目（可选，多仓库交付时以 delivery 为准） */
    private Long projectId;

    private String title;

    private String description;

    /** manual / github_issue / conversation */
    private String source;

    /** open / delivering / completed / cancelled */
    private String status;

    private Long ownerId;

    /** 关联对话（首次绑定，不可改绑） */
    private Long conversationId;

    /** 关联工作流定义（可选） */
    private Long workflowId;

    /** LoopForge 风格：需求基线分支（prd / main） */
    private String baseBranch;

    /** LoopForge 风格：需求工作分支（feature/...） */
    private String workBranch;

    /** LoopForge 风格：多仓库分支覆盖 JSON，形如 {"42":"feature/a"} */
    private String repositoryBranches;

    private LocalDateTime completedAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private Integer deleted;
}
