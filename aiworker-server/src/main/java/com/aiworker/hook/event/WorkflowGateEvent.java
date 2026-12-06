package com.aiworker.hook.event;

import java.time.Instant;
import java.util.Map;

/**
 * Workflow quality-gate lifecycle event
 * ({@code workflow:gate_passed | workflow:gate_failed | workflow:gate_paused}).
 */
public record WorkflowGateEvent(
        String type,
        Instant timestamp,
        long workspaceId,
        long runId,
        Long agentId,
        long generation,
        Long gateId,
        String gateName,
        Map<String, Object> payload) implements AiworkerHookEvent {

    public WorkflowGateEvent {
        if (type == null || !type.startsWith("workflow:")) {
            throw new IllegalArgumentException(
                    "WorkflowGateEvent.type must start with 'workflow:' but got: " + type);
        }
        if (timestamp == null) timestamp = Instant.now();
        payload = (payload == null) ? Map.of() : Map.copyOf(payload);
    }

    public static WorkflowGateEvent of(String action, long workspaceId, long runId, Long agentId,
                                       long generation, Long gateId, String gateName,
                                       Map<String, Object> payload) {
        return new WorkflowGateEvent("workflow:" + action, Instant.now(), workspaceId, runId,
                agentId, generation, gateId, gateName, payload);
    }
}
