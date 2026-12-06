package com.aiworker.workflow.evaluation;

import java.util.List;

/**
 * Everything the evaluator needs about one run, loaded once and passed
 * around as an immutable snapshot. Keeping this a plain record makes the
 * metric and suggestion rules pure and unit-testable without a database.
 */
public record EvaluationInputs(
        long workspaceId,
        long workflowId,
        Long revisionId,
        long runId,
        String runState,
        int currentReworkNo,
        List<StepFact> steps,
        List<AttemptFact> attempts,
        List<ToolFact> toolCalls,
        List<LlmFact> llmCalls,
        List<GateFact> gates,
        List<ArtifactFact> artifacts,
        List<DeliveryFact> deliveries,
        RunTiming timing
) {

    public record StepFact(String nodeName, Long agentId, String state, Long durationMs,
                           Long tokenInput, Long tokenOutput) {
    }

    public record AttemptFact(String nodeName, int attemptNo, int reworkNo, String state) {
    }

    public record ToolFact(String nodeName, String toolName, String argsHash, boolean success) {
    }

    public record LlmFact(String nodeName, String state, long promptTokens, long completionTokens,
                          long cacheReadTokens, long cacheWriteTokens) {
    }

    public record GateFact(String nodeName, Long gateId, String gateName, String phase,
                           String state, boolean timedOut, long durationMs) {
    }

    public record ArtifactFact(String relativePath, boolean required) {
    }

    public record DeliveryFact(boolean merged) {
    }

    public record RunTiming(long totalMs, long queueWaitMs) {
    }
}
