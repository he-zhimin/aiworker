package com.aiworker.workflow.runtime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_workflow_run_checkpoint")
public class RunCheckpointEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long runId;
    private Long workspaceId;
    private String label;
    private String state;
    private String relativeDir;
    private Integer fileCount;
    private Long byteSize;
    private String manifestSha256;
    private Instant createTime;
    private Instant expiresAt;
}
