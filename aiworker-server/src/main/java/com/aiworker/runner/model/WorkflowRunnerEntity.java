package com.aiworker.runner.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.Instant;

/**
 * A registered outbound execution worker. The plaintext token is returned
 * once on registration; only its SHA-256 hash is stored.
 */
@Data
@TableName("aiworker_runner")
public class WorkflowRunnerEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long workspaceId;
    private String name;
    @JsonIgnore
    private String tokenHash;
    private String version;
    private Integer protocolVersion;
    private String capabilitiesJson;
    private String status;
    private Instant lastHeartbeatAt;
    private Long createdBy;
    private Instant createTime;
    private Instant updateTime;
}
