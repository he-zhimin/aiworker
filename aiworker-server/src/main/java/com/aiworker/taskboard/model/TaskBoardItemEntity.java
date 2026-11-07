package com.aiworker.taskboard.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * A read-model projection row for the unified task board.
 *
 * <p>The board aggregates four heterogeneous work sources into one screen:
 * team tasks, running conversations, workflow runs and trigger runs. This
 * table is <em>derived</em> — the four source tables remain the single source
 * of truth. Rows are written through {@code TaskBoardProjection} at every
 * state transition and repaired by a reconciliation job, so the table can be
 * dropped and rebuilt at any time without data loss.
 *
 * @author aiworker Team
 */
@Data
@TableName("aiworker_task_board_item")
public class TaskBoardItemEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workspaceId;

    /** Source discriminator — see {@link TaskBoardSource}. */
    private String sourceType;

    /** Id of the record in the source table, kept as a string for uniformity. */
    private String sourceId;

    private String title;

    /** See {@link TaskBoardStatus} for the unified state machine. */
    private String status;

    private Long agentId;

    private Long teamId;

    /** Who asked for the work (username, IM sender id, or {@code api}). */
    private String requester;

    /** Origin channel: web / feishu / dingtalk / wecom / api / ... */
    private String channel;

    /** Nodes that failed while the run as a whole still reached an end state. */
    private Integer failureCount;

    /** Why the run is parked: approval / expert / input. NULL unless waiting. */
    private String waitingReason;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    /** Ordering key; defaults to create time so new work floats to the top. */
    private LocalDateTime sortTime;

    /** Source-specific extras (original status, trace ids, attachments, ...). */
    private String metadata;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
