package com.aiworker.workflow.runtime;

import java.util.Map;

public record DagRunSnapshot(String runtimeVersion, String schemaVersion, String graphJson,
                             Map<String, Object> inputs, long workspaceId,
                             long workflowId, long revisionId) {
    public DagRunSnapshot {
        inputs = inputs == null ? Map.of() : Map.copyOf(inputs);
    }
}
