package com.aiworker.workflow.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_dag_attempt")
public class WorkflowDagAttemptEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long runId;

    private Long workspaceId;

    @TableField(value = "node_name", updateStrategy = FieldStrategy.ALWAYS)
    private String nodeName;

    private int attemptNo;

    private int reworkNo;

    @TableField(value = "dispatch_key", updateStrategy = FieldStrategy.ALWAYS)
    private String dispatchKey;

    private String state;

    private Long generation;

    @TableField(value = "input_ref", updateStrategy = FieldStrategy.ALWAYS)
    private String inputRef;

    @TableField(value = "output_ref", updateStrategy = FieldStrategy.ALWAYS)
    private String outputRef;

    @TableField(value = "error_message", updateStrategy = FieldStrategy.ALWAYS)
    private String errorMessage;

    private Instant createdAt;

    private Instant completedAt;
}
