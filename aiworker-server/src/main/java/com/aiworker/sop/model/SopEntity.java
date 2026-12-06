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
 * A publishable SOP definition.
 */
@Data
@TableName("aiworker_sop")
public class SopEntity {

    @TableId(type = IdType.ASSIGN_ID)
    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    private Long workspaceId;

    /** Null means the SOP is available to every agent in the workspace. */
    private Long agentId;

    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String description;

    private String version;

    /** draft | published | archived */
    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String graphJson;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String triggerIntentsJson;

    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}