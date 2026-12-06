package com.aiworker.workflow.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_artifact")
public class WorkflowRunArtifactEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private Long runId;

    private Long workspaceId;

    private String nodeName;

    private Integer attemptNo;

    private Integer reworkNo;

    private String relativePath;

    private String mediaType;

    private long byteSize;

    private String sha256;

    private boolean required;

    private Instant createTime;
}
