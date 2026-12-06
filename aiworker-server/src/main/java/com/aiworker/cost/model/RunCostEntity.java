package com.aiworker.cost.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Per-run cost roll-up, recomputed from LLM telemetry. One row per run;
 * amounts are null when any contributing LLM row had no price version
 * ({@code cost_status = unknown}). Unknown is never zero.
 */
@Data
@TableName("aiworker_workflow_run_cost")
public class RunCostEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long workflowId;
    private Long runId;
    private String currency;
    private String costStatus;
    private Long promptTokens;
    private Long completionTokens;
    private Long cacheReadTokens;
    private Long cacheWriteTokens;
    private Long reasoningTokens;
    private BigDecimal inputAmount;
    private BigDecimal outputAmount;
    private BigDecimal cacheReadAmount;
    private BigDecimal cacheWriteAmount;
    private BigDecimal reasoningAmount;
    private BigDecimal totalAmount;
    private Long unpricedTokens;
    private Instant computedAt;
}
