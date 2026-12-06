package com.aiworker.workflow.runtime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_preview")
public class RunPreviewEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long runId;
    private Long workspaceId;
    private String state;
    private String sourceRelativeDir;
    private String relativeDir;
    private Integer fileCount;
    private Long byteSize;
    private Instant createTime;
    private Instant expiresAt;
}
