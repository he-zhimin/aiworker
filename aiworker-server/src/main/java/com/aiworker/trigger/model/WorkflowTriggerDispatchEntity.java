package com.aiworker.trigger.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_trigger_dispatch")
public class WorkflowTriggerDispatchEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;

    private long workspaceId;

    private long triggerId;

    private String state;

    private Instant createdAt;

    private Instant completedAt;
}
