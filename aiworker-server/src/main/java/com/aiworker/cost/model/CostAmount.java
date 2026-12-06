package com.aiworker.cost.model;

import java.math.BigDecimal;

/**
 * Money amount for one usage record. Every component is null when the
 * status is {@link CostStatus#UNKNOWN}: an unpriced call is never folded
 * into zero, otherwise run totals would silently under-report.
 */
public record CostAmount(CostStatus status,
                         String currency,
                         BigDecimal input,
                         BigDecimal output,
                         BigDecimal cacheRead,
                         BigDecimal cacheWrite,
                         BigDecimal reasoning,
                         BigDecimal total,
                         Long priceVersionId) {

    public static CostAmount unknown() {
        return new CostAmount(CostStatus.UNKNOWN, null, null, null, null, null, null, null, null);
    }
}
