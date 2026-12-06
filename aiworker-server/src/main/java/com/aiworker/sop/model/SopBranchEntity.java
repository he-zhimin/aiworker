package com.aiworker.sop.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Per-agent private branch of a shared SOP (copy-on-write).
 *
 * <p>{@code baseVersion} is the master version the branch was last synced
 * from; {@code headVersion} is the branch's own content version. Runtime
 * prefers the branch when one is active for the conversation's agent.
 */
@Data
@TableName("aiworker_agent_sop_branch")
public class SopBranchEntity {

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    private Long workspaceId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long agentId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long sopId;

    private String baseVersion;

    private String headVersion;

    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String graphJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String triggerIntentsJson;

    /** synced | diverged */
    private String syncState;

    /** active | archived */
    private String status;

    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}