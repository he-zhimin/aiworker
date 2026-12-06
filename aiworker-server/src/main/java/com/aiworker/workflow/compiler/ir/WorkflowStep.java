package com.aiworker.workflow.compiler.ir;

import com.aiworker.workflow.artifact.ArtifactContract;

/**
 * Single step in a workflow's linear step array. {@code mode} holds the
 * type-specific configuration; common fields like timeout / retry policy /
 * outputVar live here so they apply to every mode without duplication.
 */
public record WorkflowStep(
        String name,
        String agentName,
        Long agentId,
        String promptTemplate,
        StepMode mode,
        Integer timeoutSecs,
        ErrorMode errorMode,
        String outputVar,
        String outputContentType,
        String rejectTo,
        Integer maxAttempts,
        Integer maxReworks,
        ArtifactContract artifactContract,
        NodeKind nodeKind,
        ReworkPolicy reworkPolicy
) {

    public WorkflowStep(String name, String agentName, Long agentId, String promptTemplate,
                        StepMode mode, Integer timeoutSecs, ErrorMode errorMode,
                        String outputVar, String outputContentType) {
        this(name, agentName, agentId, promptTemplate, mode, timeoutSecs, errorMode,
                outputVar, outputContentType, null, null, null, null);
    }

    public WorkflowStep(String name, String agentName, Long agentId, String promptTemplate,
                        StepMode mode, Integer timeoutSecs, ErrorMode errorMode,
                        String outputVar, String outputContentType, String rejectTo,
                        Integer maxAttempts, Integer maxReworks,
                        ArtifactContract artifactContract) {
        this(name, agentName, agentId, promptTemplate, mode, timeoutSecs, errorMode,
                outputVar, outputContentType, rejectTo, maxAttempts, maxReworks,
                artifactContract, null, null);
    }

    /** Resolved content type, defaulting to {@code text} when unspecified. */
    public String effectiveOutputContentType() {
        return outputContentType == null || outputContentType.isBlank()
                ? "text"
                : outputContentType;
    }
}
