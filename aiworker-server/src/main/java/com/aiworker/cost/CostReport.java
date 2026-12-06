package com.aiworker.cost;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Multi-dimensional cost report. {@code runs} is the distinct run count across
 * every bucket; {@code unknownRuns} counts runs that had at least one
 * unpriced LLM row; {@code unpricedTokens} sums tokens that could not be
 * priced.
 */
public record CostReport(
        String dimension,
        Instant from,
        Instant to,
        String currency,
        BigDecimal totalAmount,
        long runs,
        long unknownRuns,
        long unpricedTokens,
        List<CostReportRow> rows
) {
}
