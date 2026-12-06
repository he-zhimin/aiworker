package com.aiworker.workflow.evaluation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Six scored blocks plus sub-keys, computed purely from an
 * {@link EvaluationInputs} snapshot.
 *
 * <ul>
 *   <li><b>controlFlow</b>: {@code score = 100 - 10*retries - 20*reworks}.</li>
 *   <li><b>duration</b>: {@code score = 100 - 40*queueShare - 40*slowestShare}.</li>
 *   <li><b>toolWaste</b>: {@code score = 100*(1 - (failures+duplicates)/calls)}.</li>
 *   <li><b>tokenEfficiency</b>: cache-read share of input tokens.</li>
 *   <li><b>errorRecovery</b>: recovered failed attempts / failed attempts.</li>
 *   <li><b>deliveryCompleteness</b>: 50% artifacts, 30% before-publish gate,
 *       20% merged deliveries.</li>
 * </ul>
 * Scores are clamped to 0..100; unknown/absent data scores neutrally.
 */
public record RunMetrics(
        ControlFlow controlFlow,
        Duration duration,
        ToolWaste toolWaste,
        TokenEfficiency tokenEfficiency,
        ErrorRecovery errorRecovery,
        DeliveryCompleteness deliveryCompleteness
) {

    public record ControlFlow(int score, int steps, int retries, int reworks) {
    }

    public record Duration(int score, long totalMs, long queueWaitMs,
                           String slowestNode, long slowestNodeMs) {
    }

    public record ToolWaste(int score, int calls, int failures, int duplicates, double wasteRate) {
    }

    public record TokenEfficiency(int score, long promptTokens, long completionTokens,
                                  long cacheReadTokens, long tokensPerSucceededNode,
                                  double cacheRatio) {
    }

    public record ErrorRecovery(int score, int failedAttempts, int recoveredAttempts) {
    }

    public record DeliveryCompleteness(int score, int requiredArtifacts, int presentArtifacts,
                                        boolean beforePublishGatePassed, int deliveries,
                                        int mergedDeliveries) {
    }

    public static RunMetrics compute(EvaluationInputs inputs) {
        return new RunMetrics(controlFlow(inputs), duration(inputs), toolWaste(inputs),
                tokenEfficiency(inputs), errorRecovery(inputs), deliveryCompleteness(inputs));
    }

    /** Two-decimal average of the six block scores. */
    public static BigDecimal overallScore(RunMetrics metrics) {
        int sum = metrics.controlFlow.score() + metrics.duration.score() + metrics.toolWaste.score()
                + metrics.tokenEfficiency.score() + metrics.errorRecovery.score()
                + metrics.deliveryCompleteness.score();
        return BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(6), 2, RoundingMode.HALF_UP);
    }

    private static ControlFlow controlFlow(EvaluationInputs inputs) {
        Set<String> nodes = new HashSet<>();
        int retries = 0;
        for (EvaluationInputs.AttemptFact attempt : inputs.attempts()) {
            if (attempt.nodeName() != null) nodes.add(attempt.nodeName());
            retries += Math.max(0, attempt.attemptNo() - 1);
        }
        for (EvaluationInputs.StepFact step : inputs.steps()) {
            if (step.nodeName() != null) nodes.add(step.nodeName());
        }
        int reworks = Math.max(0, inputs.currentReworkNo());
        int score = clamp(100 - 10 * retries - 20 * reworks);
        return new ControlFlow(score, nodes.size(), retries, reworks);
    }

    private static Duration duration(EvaluationInputs inputs) {
        long totalMs = Math.max(0L, inputs.timing().totalMs());
        long queueWaitMs = Math.max(0L, inputs.timing().queueWaitMs());
        String slowestNode = null;
        long slowestMs = 0L;
        for (EvaluationInputs.StepFact step : inputs.steps()) {
            long ms = step.durationMs() == null ? 0L : step.durationMs();
            if (ms > slowestMs) {
                slowestMs = ms;
                slowestNode = step.nodeName();
            }
        }
        double queueShare = totalMs <= 0 ? 0 : Math.min(1.0, (double) queueWaitMs / totalMs);
        double slowestShare = totalMs <= 0 ? 0 : Math.min(1.0, (double) slowestMs / totalMs);
        int score = clamp((int) Math.round(100 - 40 * queueShare - 40 * slowestShare));
        return new Duration(score, totalMs, queueWaitMs, slowestNode, slowestMs);
    }

    private static ToolWaste toolWaste(EvaluationInputs inputs) {
        Map<String, Integer> byCall = new HashMap<>();
        int failures = 0;
        for (EvaluationInputs.ToolFact call : inputs.toolCalls()) {
            if (!call.success()) failures++;
            if (call.argsHash() != null) {
                String key = call.nodeName() + "\u0000" + call.toolName() + "\u0000" + call.argsHash();
                byCall.merge(key, 1, Integer::sum);
            }
        }
        int duplicates = 0;
        for (int count : byCall.values()) {
            if (count > 1) duplicates += count - 1;
        }
        int calls = inputs.toolCalls().size();
        double wasteRate = calls == 0 ? 0 : (double) (failures + duplicates) / calls;
        int score = calls == 0 ? 100 : clamp((int) Math.round(100 * (1 - wasteRate)));
        return new ToolWaste(score, calls, failures, duplicates, round4(wasteRate));
    }

    private static TokenEfficiency tokenEfficiency(EvaluationInputs inputs) {
        long prompt = 0, completion = 0, cacheRead = 0, cacheWrite = 0;
        Set<String> succeededNodes = new HashSet<>();
        for (EvaluationInputs.LlmFact call : inputs.llmCalls()) {
            prompt += call.promptTokens();
            completion += call.completionTokens();
            cacheRead += call.cacheReadTokens();
            cacheWrite += call.cacheWriteTokens();
            if ("succeeded".equalsIgnoreCase(call.state()) && call.nodeName() != null) {
                succeededNodes.add(call.nodeName());
            }
        }
        long totalTokens = prompt + completion + cacheRead + cacheWrite;
        long perNode = succeededNodes.isEmpty() ? 0 : totalTokens / succeededNodes.size();
        double cacheRatio = (prompt + cacheRead) == 0 ? 0 : (double) cacheRead / (prompt + cacheRead);
        int score = totalTokens == 0 ? 100 : clamp((int) Math.round(cacheRatio * 100));
        return new TokenEfficiency(score, prompt, completion, cacheRead, perNode, round4(cacheRatio));
    }

    private static ErrorRecovery errorRecovery(EvaluationInputs inputs) {
        int failed = 0;
        int recovered = 0;
        Map<String, Integer> highestCompleted = new HashMap<>();
        for (EvaluationInputs.AttemptFact attempt : inputs.attempts()) {
            if (isCompleted(attempt.state()) && attempt.nodeName() != null) {
                highestCompleted.merge(attempt.nodeName(), attempt.attemptNo(), Math::max);
            }
        }
        for (EvaluationInputs.AttemptFact attempt : inputs.attempts()) {
            if (!isFailed(attempt.state())) continue;
            failed++;
            Integer completedAt = highestCompleted.get(attempt.nodeName());
            if (completedAt != null && completedAt > attempt.attemptNo()) {
                recovered++;
            }
        }
        int score = failed == 0 ? 100 : clamp((int) Math.round(100.0 * recovered / failed));
        return new ErrorRecovery(score, failed, recovered);
    }

    private static DeliveryCompleteness deliveryCompleteness(EvaluationInputs inputs) {
        int required = 0;
        int present = 0;
        for (EvaluationInputs.ArtifactFact artifact : inputs.artifacts()) {
            if (artifact.required()) {
                required++;
                present++;
            }
        }
        boolean gatePassed = inputs.gates().stream().anyMatch(g ->
                "before_publish".equalsIgnoreCase(g.phase()) && "gate_passed".equalsIgnoreCase(g.state()));
        int deliveries = inputs.deliveries().size();
        int merged = 0;
        for (EvaluationInputs.DeliveryFact delivery : inputs.deliveries()) {
            if (delivery.merged()) merged++;
        }
        double artifactRatio = required == 0 ? 1.0 : (double) present / required;
        double deliveryRatio = deliveries == 0 ? 1.0 : (double) merged / deliveries;
        int score = clamp((int) Math.round(100 * (0.5 * artifactRatio
                + 0.3 * (gatePassed ? 1.0 : 0.0) + 0.2 * deliveryRatio)));
        return new DeliveryCompleteness(score, required, present, gatePassed, deliveries, merged);
    }

    private static boolean isCompleted(String state) {
        return state != null && state.toLowerCase(Locale.ROOT).equals("completed");
    }

    private static boolean isFailed(String state) {
        return state != null && state.toLowerCase(Locale.ROOT).equals("failed");
    }

    private static double round4(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    private static int clamp(int score) {
        return Math.max(0, Math.min(100, score));
    }
}
