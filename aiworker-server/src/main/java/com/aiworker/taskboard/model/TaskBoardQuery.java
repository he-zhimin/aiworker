package com.aiworker.taskboard.model;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Filter criteria for the unified task board. Every dimension is optional;
 * an empty query returns the most recent work in the workspace.
 *
 * @author aiworker Team
 */
@Data
public class TaskBoardQuery {

    private Long workspaceId;

    /** One or more {@link TaskBoardSource} values. */
    private String[] sourceTypes;

    /** One or more {@link TaskBoardStatus} values. */
    private String[] statuses;

    private Long agentId;

    /** 员工可见范围（受限账号使用）；与 {@link #agentId} 互斥，优先 agentId。 */
    private List<Long> agentIds;

    private Long teamId;

    private LocalDateTime from;

    private LocalDateTime to;

    private Integer limit = 50;

    private Integer offset = 0;
}
