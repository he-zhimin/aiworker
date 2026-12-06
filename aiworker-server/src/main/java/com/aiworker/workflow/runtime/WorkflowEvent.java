package com.aiworker.workflow.runtime;

import java.time.Instant;
import java.util.Map;

public record WorkflowEvent(long runId, long workspaceId, long eventSeq, String eventId,
                            String eventType, String nodeName, Map<String, Object> payload,
                            Instant createdAt) {
    public WorkflowEvent {
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }
}
