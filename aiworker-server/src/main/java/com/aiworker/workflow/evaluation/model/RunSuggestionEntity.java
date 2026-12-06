package com.aiworker.workflow.evaluation.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_suggestion")
public class RunSuggestionEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long evaluationId;
    private Long workspaceId;
    private Long workflowId;
    private Long runId;
    private String type;
    private String targetJson;
    private String payloadJson;
    private String rationale;
    private String status;
    private Long appliedRevisionId;
    private Long appliedBy;
    private Instant appliedAt;
    private Instant createTime;
}
