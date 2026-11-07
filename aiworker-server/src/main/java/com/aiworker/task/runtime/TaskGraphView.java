package com.aiworker.task.runtime;

import java.util.List;

/**
 * Read-only, source-agnostic view of one task graph (a plan or a team board).
 *
 * <p>Produced by a {@link TaskRuntime} adapter. The graph is intentionally
 * lossless only at the level common to both sources — nodes, dependency edges,
 * status and artifacts. Source-specific fields stay in the source tables; this
 * view exists so callers do not need to know which taxonomy they are reading.
 *
 * @param sourceType {@code plan} or {@code team}
 * @param ownerId    plan id / team id
 * @param goal       plan goal or team name; may be null
 * @param status     graph-level status (plan status / "active" for a team)
 * @param nodes      nodes in display order
 */
public record TaskGraphView(
        String sourceType,
        Long ownerId,
        String goal,
        String status,
        List<TaskNodeView> nodes) {

    public TaskGraphView {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
    }
}