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
 * Immutable snapshot of a per-agent SOP branch version.
 */
@Data
@TableName("aiworker_agent_sop_branch_version")
public class SopBranchVersionEntity {

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    private Long workspaceId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long agentId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long sopId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long branchId;

    private String version;

    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String graphJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String triggerIntentsJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String note;

    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}