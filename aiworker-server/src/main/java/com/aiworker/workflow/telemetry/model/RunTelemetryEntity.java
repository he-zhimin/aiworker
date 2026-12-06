package com.aiworker.workflow.telemetry.model;

import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One row of run-scoped telemetry. The record shape is wide on purpose: run,
 * LLM, tool and gate rows share the table so reports can aggregate without
 * unions, while columns that do not apply to a category stay null.
 */
@Data
@TableName("aiworker_workflow_run_telemetry")
public class RunTelemetryEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long runId;
    private TelemetryCategory category;
    private String nodeName;
    private Integer attemptNo;
    private Integer reworkNo;
    private String toolName;
    private String argsHash;
    private Long gateId;
    private String gateName;
    private String phase;
    private String provider;
    private String model;
    private Long promptTokens;
    private Long completionTokens;
    private Long cacheReadTokens;
    private Long cacheWriteTokens;
    private Long reasoningTokens;
    private Long durationMs;
    private Long queueWaitMs;
    private String state;
    private String errorType;
    private String errorMessage;
    private BigDecimal costAmount;
    private String costStatus;
    private String currency;
    private Long priceVersionId;
    private Instant createTime;
}
