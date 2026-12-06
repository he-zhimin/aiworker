package com.aiworker.cost;

import java.math.BigDecimal;

/**
 * One aggregation bucket. {@code totalAmount} sums only priced rows (unknown
 * rows contribute nothing); unknown work is visible through
 * {@code unknownRuns} and {@code unpricedTokens}.
 */
public record CostReportRow(
        String key,
        String currency,
        long runs,
        long unknownRuns,
        long promptTokens,
        long completionTokens,
        long cacheReadTokens,
        long cacheWriteTokens,
        long reasoningTokens,
        BigDecimal totalAmount,
        long unpricedTokens
) {
}
