package com.aiworker.workflow.evaluation;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RunMetricsTest {

    @Test
    void controlFlowCountsRetriesAndReworks() {
        RunMetrics metrics = RunMetrics.compute(base()
                .currentReworkNo(1)
                .attempts(List.of(
                        new EvaluationInputs.AttemptFact("build", 1, 0, "failed"),
                        new EvaluationInputs.AttemptFact("build", 2, 0, "failed"),
                        new EvaluationInputs.AttemptFact("build", 3, 0, "completed")))
                .build());

        RunMetrics.ControlFlow flow = metrics.controlFlow();
        assertEquals(1, flow.steps());
        assertEquals(3, flow.retries());
        assertEquals(1, flow.reworks());
        assertEquals(50, flow.score());
    }

    @Test
    void durationReflectsQueueWaitAndSlowestNode() {
        RunMetrics metrics = RunMetrics.compute(base()
                .timing(new EvaluationInputs.RunTiming(10_000L, 2_000L))
                .steps(List.of(
                        new EvaluationInputs.StepFact("build", 1L, "completed", 5_000L, 10L, 20L),
                        new EvaluationInputs.StepFact("review", 2L, "completed", 1_000L, 10L, 20L)))
                .build());

        RunMetrics.Duration duration = metrics.duration();
        assertEquals(10_000L, duration.totalMs());
        assertEquals(2_000L, duration.queueWaitMs());
        assertEquals("build", duration.slowestNode());
        assertEquals(5_000L, duration.slowestNodeMs());
        assertEquals(72, duration.score());
    }

    @Test
    void toolWasteCombinesFailuresAndDuplicates() {
        RunMetrics metrics = RunMetrics.compute(base()
                .toolCalls(List.of(
                        new EvaluationInputs.ToolFact("build", "shell", "h", true),
                        new EvaluationInputs.ToolFact("build", "shell", "h", true),
                        new EvaluationInputs.ToolFact("build", "shell", "h", true),
                        new EvaluationInputs.ToolFact("build", "shell", "x", false),
                        new EvaluationInputs.ToolFact("build", "shell", "y", false)))
                .build());

        RunMetrics.ToolWaste waste = metrics.toolWaste();
        assertEquals(5, waste.calls());
        assertEquals(2, waste.failures());
        assertEquals(2, waste.duplicates());
        assertEquals(0.8, waste.wasteRate(), 1e-9);
        assertEquals(20, waste.score());
    }

    @Test
    void tokenEfficiencyUsesCacheRatioAndPerNodeSpend() {
        RunMetrics metrics = RunMetrics.compute(base()
                .llmCalls(List.of(
                        new EvaluationInputs.LlmFact("build", "succeeded", 100L, 10L, 50L, 0L),
                        new EvaluationInputs.LlmFact("review", "succeeded", 50L, 40L, 0L, 0L)))
                .build());

        RunMetrics.TokenEfficiency tokens = metrics.tokenEfficiency();
        assertEquals(150L, tokens.promptTokens());
        assertEquals(50L, tokens.completionTokens());
        assertEquals(50L, tokens.cacheReadTokens());
        assertEquals(125L, tokens.tokensPerSucceededNode());
        assertEquals(0.25, tokens.cacheRatio(), 1e-9);
        assertEquals(25, tokens.score());
    }

    @Test
    void errorRecoveryCountsFailedAttemptsRecoveredByLaterCompletion() {
        RunMetrics metrics = RunMetrics.compute(base()
                .attempts(List.of(
                        new EvaluationInputs.AttemptFact("build", 1, 0, "failed"),
                        new EvaluationInputs.AttemptFact("build", 2, 0, "completed"),
                        new EvaluationInputs.AttemptFact("review", 1, 0, "failed")))
                .build());

        RunMetrics.ErrorRecovery recovery = metrics.errorRecovery();
        assertEquals(2, recovery.failedAttempts());
        assertEquals(1, recovery.recoveredAttempts());
        assertEquals(50, recovery.score());
    }

    @Test
    void deliveryCompletenessWeighsArtifactsGateAndMerges() {
        RunMetrics metrics = RunMetrics.compute(base()
                .artifacts(List.of(
                        new EvaluationInputs.ArtifactFact("report.md", true),
                        new EvaluationInputs.ArtifactFact("preview.png", true)))
                .gates(List.of(new EvaluationInputs.GateFact("build", 9L, "unit-tests",
                        "before_publish", "gate_passed", false, 1_000L)))
                .deliveries(List.of(
                        new EvaluationInputs.DeliveryFact(true),
                        new EvaluationInputs.DeliveryFact(false)))
                .build());

        RunMetrics.DeliveryCompleteness delivery = metrics.deliveryCompleteness();
        assertEquals(2, delivery.requiredArtifacts());
        assertEquals(2, delivery.presentArtifacts());
        assertEquals(true, delivery.beforePublishGatePassed());
        assertEquals(2, delivery.deliveries());
        assertEquals(1, delivery.mergedDeliveries());
        assertEquals(90, delivery.score());
    }

    @Test
    void overallIsTheAverageOfTheSixBlocks() {
        RunMetrics metrics = RunMetrics.compute(base().build());

        int sum = metrics.controlFlow().score() + metrics.duration().score()
                + metrics.toolWaste().score() + metrics.tokenEfficiency().score()
                + metrics.errorRecovery().score() + metrics.deliveryCompleteness().score();
        java.math.BigDecimal expected = java.math.BigDecimal.valueOf(sum)
                .divide(java.math.BigDecimal.valueOf(6), 2, java.math.RoundingMode.HALF_UP);
        assertEquals(0, expected.compareTo(RunMetrics.overallScore(metrics)));
    }

    @Test
    void emptyRunScoresNeutralOnCheapDimensions() {
        RunMetrics metrics = RunMetrics.compute(base().build());

        assertEquals(0, metrics.controlFlow().retries());
        assertNull(metrics.duration().slowestNode());
        assertEquals(100, metrics.toolWaste().score());
        assertEquals(100, metrics.tokenEfficiency().score());
        assertEquals(100, metrics.errorRecovery().score());
        assertEquals(70, metrics.deliveryCompleteness().score());
    }

    private static Builder base() {
        return new Builder();
    }

    private static final class Builder {
        private int currentReworkNo;
        private List<EvaluationInputs.StepFact> steps = List.of();
        private List<EvaluationInputs.AttemptFact> attempts = List.of();
        private List<EvaluationInputs.ToolFact> toolCalls = List.of();
        private List<EvaluationInputs.LlmFact> llmCalls = List.of();
        private List<EvaluationInputs.GateFact> gates = List.of();
        private List<EvaluationInputs.ArtifactFact> artifacts = List.of();
        private List<EvaluationInputs.DeliveryFact> deliveries = List.of();
        private EvaluationInputs.RunTiming timing = new EvaluationInputs.RunTiming(0L, 0L);

        Builder currentReworkNo(int value) { this.currentReworkNo = value; return this; }
        Builder steps(List<EvaluationInputs.StepFact> value) { this.steps = value; return this; }
        Builder attempts(List<EvaluationInputs.AttemptFact> value) { this.attempts = value; return this; }
        Builder toolCalls(List<EvaluationInputs.ToolFact> value) { this.toolCalls = value; return this; }
        Builder llmCalls(List<EvaluationInputs.LlmFact> value) { this.llmCalls = value; return this; }
        Builder gates(List<EvaluationInputs.GateFact> value) { this.gates = value; return this; }
        Builder artifacts(List<EvaluationInputs.ArtifactFact> value) { this.artifacts = value; return this; }
        Builder deliveries(List<EvaluationInputs.DeliveryFact> value) { this.deliveries = value; return this; }
        Builder timing(EvaluationInputs.RunTiming value) { this.timing = value; return this; }

        EvaluationInputs build() {
            return new EvaluationInputs(7L, 3L, 2L, 42L, "completed", currentReworkNo,
                    steps, attempts, toolCalls, llmCalls, gates, artifacts, deliveries, timing);
        }
    }
}
