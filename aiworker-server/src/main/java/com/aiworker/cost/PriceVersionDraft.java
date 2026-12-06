package com.aiworker.cost;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Input payload for creating or updating a price version. Prices are per
 * one million tokens; the window is half-open [effectiveFrom, effectiveTo).
 */
public record PriceVersionDraft(String provider, String model, String currency,
                                BigDecimal inputPricePerM, BigDecimal outputPricePerM,
                                BigDecimal cacheReadPricePerM, BigDecimal cacheWritePricePerM,
                                BigDecimal reasoningPricePerM,
                                Instant effectiveFrom, Instant effectiveTo,
                                Boolean enabled, String note) {
}
