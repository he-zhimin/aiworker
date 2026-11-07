package com.aiworker.task.runtime;

import java.util.List;

/**
 * A single node in the unified task graph.
 *
 * <p>Both plan steps ({@code aiworker_sub_plan}) and team tasks
 * ({@code aiworker_team_task}) are projected into this shape so an operator/UI can
 * traverse either source with one model: identity, display position, status,
 * prerequisite edges, and the structured artifact the node produced.
 *
 * @param nodeId          stable id within its source (e.g. {@code step-2}, task id)
 * @param position        1-based display position (step number / task number)
 * @param title           human title (step description / task subject)
 * @param status          native status string (pending / running / completed / ...)
 * @param dependsOn       ids of prerequisite nodes in the same graph
 * @param artifactPayload structured artifact JSON or result text; may be null
 * @param agentId         executor agent id when known; may be null
 */
public record TaskNodeView(
        String nodeId,
        int position,
        String title,
        String status,
        List<String> dependsOn,
        String artifactPayload,
        Long agentId) {

    public TaskNodeView {
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
    }
}