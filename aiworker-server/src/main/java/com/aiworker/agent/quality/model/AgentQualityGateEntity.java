package com.aiworker.agent.quality.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.Instant;

@Data
@TableName("aiworker_agent_quality_gate")
public class AgentQualityGateEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long agentId;
    private Long workspaceId;
    private String name;
    private String mode;
    private String stage;
    private String onFailure;
    private String executionScope;
    private String commandText;
    private Integer timeoutSecs;
    private Boolean enabled;
    private Integer sortOrder;
    private Instant createTime;
    private Instant updateTime;
}
