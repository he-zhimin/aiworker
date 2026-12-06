package com.aiworker.requirement.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 需求在某个仓库的一次交付：一个需求对同一项目只允许一条（唯一
 * {@code (requirement_id, project_id)}）；{@code workflow_run_id} 用于
 * 让 mr 质量门禁反查关联交付。
 */
@Data
@TableName("aiworker_requirement_delivery")
public class RequirementDeliveryEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workspaceId;

    private Long requirementId;

    private Long projectId;

    private String repoUrl;

    private String provider;

    private String providerProjectRef;

    private String sourceBranch;

    private String targetBranch;

    private Integer prNumber;

    private String prUrl;

    /** open / merged / closed */
    private String state;

    private LocalDateTime mergedAt;

    private Long workflowRunId;

    private LocalDateTime lastSyncedAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
