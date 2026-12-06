package com.aiworker.workflow.runtime;

public class LeaseBusyException extends IllegalStateException {
    public LeaseBusyException(String message) {
        super(message);
    }
}
