package com.aiworker.workflow.runtime;

import java.time.Instant;

public record DagExecution(WorkflowLease lease, long attemptNo, long reworkNo, String dispatchKey, String nodeName) {
    public DagExecution(WorkflowLease lease, long attemptNo, long reworkNo, String dispatchKey) {
        this(lease, attemptNo, reworkNo, dispatchKey, null);
    }
}
