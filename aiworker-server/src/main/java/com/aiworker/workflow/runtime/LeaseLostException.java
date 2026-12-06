package com.aiworker.workflow.runtime;

public class LeaseLostException extends IllegalStateException {
    public LeaseLostException(String message) {
        super(message);
    }
}
