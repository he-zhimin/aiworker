package com.aiworker.workflow.runtime;

import com.aiworker.cost.model.UsageTokens;

/**
 * Token usage and runtime model attribution captured from one agent
 * invocation. Cache / reasoning buckets may be zero when the provider does
 * not report them.
 */
public record AgentInvocation(String content,
                              long promptTokens,
                              long completionTokens,
                              long cacheReadTokens,
                              long cacheWriteTokens,
                              long reasoningTokens,
                              String runtimeModel,
                              String runtimeProvider) {

    public UsageTokens usageTokens() {
        return new UsageTokens(promptTokens, completionTokens, cacheReadTokens,
                cacheWriteTokens, reasoningTokens);
    }
}
