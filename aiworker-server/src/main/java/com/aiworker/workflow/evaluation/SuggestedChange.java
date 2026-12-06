package com.aiworker.workflow.evaluation;

import java.util.Map;

/**
 * One proposed change. {@code target} names what to patch and
 * {@code payload} carries the patch plus evidence ids so an operator can
 * audit why the engine suggested it.
 */
public record SuggestedChange(
        SuggestionType type,
        Map<String, Object> target,
        Map<String, Object> payload,
        String rationale
) {
}
