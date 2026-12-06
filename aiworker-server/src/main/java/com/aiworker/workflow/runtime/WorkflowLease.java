package com.aiworker.workflow.runtime;

import java.time.Instant;

public record WorkflowLease(long runId, long workspaceId, String owner, long generation, Instant expiresAt) {
}
