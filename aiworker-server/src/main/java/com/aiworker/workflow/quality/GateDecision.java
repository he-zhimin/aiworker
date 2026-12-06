package com.aiworker.workflow.quality;

/**
 * Evaluation result for one stage of quality gates. {@code blocked=false}
 * means every active gate passed (or none are configured). When blocked,
 * {@code onFailure} carries the policy the caller must apply
 * ({@code fail} / {@code loop} / {@code reject} / {@code human}), and
 * {@code requiresHuman} marks gates that must pause for an operator.
 */
public record GateDecision(boolean blocked, boolean requiresHuman, String onFailure,
                           String message, Long gateId, String gateName) {

    public static GateDecision pass() {
        return new GateDecision(false, false, null, "passed", null, null);
    }
}
