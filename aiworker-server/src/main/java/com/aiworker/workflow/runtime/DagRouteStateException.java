package com.aiworker.workflow.runtime;

public class DagRouteStateException extends IllegalStateException {
    public DagRouteStateException(String message) {
        super(message);
    }

    public DagRouteStateException(String message, Throwable cause) {
        super(message, cause);
    }
}
