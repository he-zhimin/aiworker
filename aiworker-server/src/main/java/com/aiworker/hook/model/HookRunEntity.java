package com.aiworker.hook.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/** Hook 触发审计（RFC-017）。对应 {@code aiworker_hook_run}。 */
@Data
@TableName("aiworker_hook_run")
public class HookRunEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long hookId;
    private String eventType;
    /** {@code com.aiworker.hook.action.HookResult.Status#name()} */
    private String status;
    private Integer durationMs;
    private String message;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
