package com.aiworker.cost;

import com.aiworker.cost.model.CostAmount;
import com.aiworker.cost.model.CostStatus;
import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.model.UsageTokens;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Converts token usage into a money amount. Prices are per one million
 * tokens and amounts keep six decimal places. A missing price version is
 * {@link CostStatus#UNKNOWN} with all components null — never zero.
 */
@Component
public class CostCalculator {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000L);
    private static final int SCALE = 6;

    public CostAmount calculate(UsageTokens usage, PriceVersionEntity price) {
        if (usage == null) throw new IllegalArgumentException("usage is required");
        requireNonNegative(usage.prompt(), "prompt");
        requireNonNegative(usage.completion(), "completion");
        requireNonNegative(usage.cacheRead(), "cacheRead");
        requireNonNegative(usage.cacheWrite(), "cacheWrite");
        requireNonNegative(usage.reasoning(), "reasoning");
        if (price == null) {
            return CostAmount.unknown();
        }
        if (price.getCurrency() == null || price.getCurrency().isBlank()) {
            return CostAmount.unknown();
        }
        BigDecimal input = amount(usage.prompt(), price.getInputPricePerM());
        BigDecimal output = amount(usage.completion(), price.getOutputPricePerM());
        BigDecimal cacheRead = amount(usage.cacheRead(), price.getCacheReadPricePerM());
        BigDecimal cacheWrite = amount(usage.cacheWrite(), price.getCacheWritePricePerM());
        BigDecimal reasoning = amount(usage.reasoning(), price.getReasoningPricePerM());
        BigDecimal total = input.add(output).add(cacheRead).add(cacheWrite).add(reasoning);
        return new CostAmount(CostStatus.ESTIMATED, price.getCurrency(),
                input, output, cacheRead, cacheWrite, reasoning, total, price.getId());
    }

    public CostAmount reported(BigDecimal total, String currency) {
        if (total == null) {
            throw new IllegalArgumentException("reported total is required");
        }
        if (total.signum() < 0) {
            throw new IllegalArgumentException("reported total must not be negative: total=" + total.toPlainString());
        }
        String normalized = currency == null || currency.isBlank() ? null : currency.trim().toUpperCase();
        if (normalized == null) {
            throw new IllegalArgumentException("reported currency is required: total=" + total.toPlainString());
        }
        return new CostAmount(CostStatus.REPORTED, normalized,
                null, null, null, null, null, total.setScale(SCALE, RoundingMode.HALF_UP), null);
    }

    private static BigDecimal amount(long tokens, BigDecimal pricePerM) {
        if (pricePerM == null || tokens == 0) {
            return BigDecimal.ZERO.setScale(SCALE, RoundingMode.HALF_UP);
        }
        return pricePerM.multiply(BigDecimal.valueOf(tokens))
                .divide(MILLION, SCALE, RoundingMode.HALF_UP);
    }

    private static void requireNonNegative(long value, String field) {
        if (value < 0) {
            throw new IllegalArgumentException("token count must not be negative: " + field + "=" + value);
        }
    }
}
