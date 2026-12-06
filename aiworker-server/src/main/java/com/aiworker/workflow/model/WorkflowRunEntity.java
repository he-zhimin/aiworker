package com.aiworker.workflow.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * Workflow run instance. Run is locked to a specific revision for stability
 * even when later revisions are published. Initial input and final output are
 * stored as payload URIs to avoid bloating the run row.
 */
@Data
@TableName("aiworker_workflow_run")
public class WorkflowRunEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long workflowId;

    private Long revisionId;

    private Long workspaceId;

    /** State machine value: pending / running / paused / succeeded / failed / cancelled / timed_out. */
    private String state;

    @TableField(value = "triggered_by", updateStrategy = FieldStrategy.ALWAYS)
    private String triggeredBy;

    @TableField(value = "triggered_meta", updateStrategy = FieldStrategy.ALWAYS)
    private String triggeredMeta;

    @TableField(value = "initial_input_ref", updateStrategy = FieldStrategy.ALWAYS)
    private String initialInputRef;

    @TableField(value = "final_output_ref", updateStrategy = FieldStrategy.ALWAYS)
    private String finalOutputRef;

    @TableField(value = "error_message", updateStrategy = FieldStrategy.ALWAYS)
    private String errorMessage;

    @TableField(value = "started_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime startedAt;

    @TableField(value = "completed_at", updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime completedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(value = "runtime_version", updateStrategy = FieldStrategy.ALWAYS)
    private String runtimeVersion;

    @TableField(value = "snapshot_ref", updateStrategy = FieldStrategy.ALWAYS)
    private String snapshotRef;

    @TableField(value = "lease_owner", updateStrategy = FieldStrategy.ALWAYS)
    private String leaseOwner;

    @TableField(value = "lease_expires_at", updateStrategy = FieldStrategy.ALWAYS)
    private Instant leaseExpiresAt;

    @TableField(value = "lease_generation", updateStrategy = FieldStrategy.ALWAYS)
    private long leaseGeneration;

    @TableField(value = "event_seq", updateStrategy = FieldStrategy.ALWAYS)
    private long eventSeq;

    @TableField(value = "current_rework_no", updateStrategy = FieldStrategy.ALWAYS)
    private int currentReworkNo;

    @TableField(value = "cancel_requested_at", updateStrategy = FieldStrategy.ALWAYS)
    private Instant cancelRequestedAt;

    // Hard-delete only (project convention); column kept for schema compat.
    private Integer deleted;
}
