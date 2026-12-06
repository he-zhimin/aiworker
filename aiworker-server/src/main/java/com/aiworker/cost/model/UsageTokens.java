package com.aiworker.cost.model;

/**
 * Token usage of one LLM call. Cache and reasoning buckets are tracked
 * separately because providers price them differently and a caller may
 * legitimately not know them (null becomes zero at pricing time).
 */
public record UsageTokens(long prompt, long completion, long cacheRead, long cacheWrite, long reasoning) {

    public static UsageTokens of(long prompt, long completion) {
        return new UsageTokens(prompt, completion, 0, 0, 0);
    }

    public long totalTokens() {
        return prompt + completion + cacheRead + cacheWrite + reasoning;
    }
}
