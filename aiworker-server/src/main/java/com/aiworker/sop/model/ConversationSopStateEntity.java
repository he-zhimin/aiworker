package com.aiworker.sop.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Per-conversation SOP progress: active SOP, current node and collected
 * slots. One row per conversation (logical delete keeps history).
 */
@Data
@TableName("aiworker_conversation_sop_state")
public class ConversationSopStateEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String conversationId;

    private Long workspaceId;

    private Long sopId;

    /** Active per-agent branch, when one was used to activate the SOP. */
    private Long branchId;

    private String nodeId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String slotsJson;

    /** active | waiting_human | completed | cancelled */
    private String status;

    private LocalDateTime startedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}