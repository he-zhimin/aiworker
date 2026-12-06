package com.aiworker.workflow.artifact;

public class ArtifactViolationException extends RuntimeException {

    public ArtifactViolationException(String message) {
        super(message);
    }

    public ArtifactViolationException(String message, Throwable cause) {
        super(message, cause);
    }
}
