package com.aiworker.workflow.model;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_event")
public class WorkflowRunEventEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long runId;

    private Long workspaceId;

    private long eventSeq;

    private String eventId;

    private String eventType;

    @TableField(value = "node_name", updateStrategy = FieldStrategy.ALWAYS)
    private String nodeName;

    @TableField(value = "payload_json", updateStrategy = FieldStrategy.ALWAYS)
    private String payloadJson;

    private Instant createdAt;
}
