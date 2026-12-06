package com.aiworker.requirement.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 需求与外部 Issue 的关联。{@code (workspace_id, source, external_id)}
 * 唯一，保证同一 Issue 重复导入只产生一条需求。
 */
@Data
@TableName("aiworker_requirement_issue_link")
public class RequirementIssueLinkEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workspaceId;

    private Long requirementId;

    /** github / gitlab */
    private String source;

    /** 平台侧 Issue 唯一标识，例如 owner/repo#42 */
    private String externalId;

    private String externalUrl;

    /** imported / synced / closed */
    private String syncStatus;

    private LocalDateTime lastSyncedAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
