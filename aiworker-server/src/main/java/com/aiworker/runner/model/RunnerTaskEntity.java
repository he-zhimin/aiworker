package com.aiworker.runner.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

/**
 * One outbound command handed to a remote runner. Rows are keyed by
 * {@code dispatchKey} so a retried DAG node reuses the existing task instead
 * of executing the command twice.
 */
@Data
@TableName("aiworker_runner_task")
public class RunnerTaskEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long runId;
    private String nodeName;
    private Integer attemptNo;
    private Integer reworkNo;
    private Long generation;
    private String dispatchKey;
    private String commandText;
    private Integer timeoutSeconds;
    private String status;
    private Long runnerId;
    private String leaseId;
    private Instant leaseExpiresAt;
    private Integer attempts;
    private Integer maxAttempts;
    private Integer exitCode;
    private String outputRef;
    private String errorMessage;
    private Integer cancelRequested;
    private Instant createTime;
    private Instant claimedAt;
    private Instant startedAt;
    private Instant finishedAt;
    private Instant updateTime;
}
