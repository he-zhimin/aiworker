package com.aiworker.workflow.evaluation.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_evaluation")
public class RunEvaluationEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private Long workflowId;
    private Long runId;
    private Long revisionId;
    private String metricsJson;
    private String findingsJson;
    private BigDecimal overallScore;
    private Long createdBy;
    private Instant createTime;
}
