package com.aiworker.agent.delegation;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Persistent record of one sub-agent delegation instance.
 *
 * <p>Backs {@link SubagentRegistry} so the in-memory delegation tree survives a
 * restart and is visible across instances. One row covers the full lifecycle
 * from {@code register} to a terminal status; rows are never physically deleted,
 * {@code status} + {@code endedAt} express completion (audit / reconciliation
 * trail). Writes are off the hot path: {@code SubagentRegistry} mutates the
 * memory map synchronously and a {@code @Async} listener persists asynchronously
 * (same pattern as {@code AuditEventService#insertAsync}).
 *
 * <p>Schema / uniqueness are defined in the V184 migration. The unique index on
 * {@code subagent_id} ({@code uk_subagent_sid}) is the write-conflict arbiter:
 * an {@code upsert} specialised on that key lets re-registration of the same id
 * after a replay update the row instead of duplicating it.
 *
 * @author aiworker Team
 */
@Data
@TableName("aiworker_subagent")
public class SubagentEntity {

    /** Surrogate PK; {@link #subagentId} is the business key. */
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** Business id {@code sa-<epoch_ms>-<8 hex>}, stable across the run. */
    private String subagentId;

    /** Immediate parent conversation that spawned this child. */
    private String parentConversationId;

    /** The child conversation the delegated agent runs in. */
    private String childConversationId;

    /** Parent subagent id (null for first-level children); rebuilds the tree. */
    private String parentSubagentId;

    /** Delegated target agent id. */
    private Long agentId;

    /** Task/objective passed to the child agent. */
    private String goal;

    /** One of running/completed/interrupted/stale/timeout. */
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private String status;

    /** 1-based tree depth; 1 = direct child of the root conversation. */
    private Integer depth;

    /** Human-facing conversation the whole tree reports into. */
    private String rootConversationId;

    private Integer toolCount;

    private String lastTool;

    private String currentPhase;

    private LocalDateTime startedAt;

    /** Set when the sub-agent reaches a terminal status. */
    @TableField(value = "ended_at", updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private LocalDateTime endedAt;

    /** Terminal result text (best-effort, may be null for interrupted/timeout). */
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private String result;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}