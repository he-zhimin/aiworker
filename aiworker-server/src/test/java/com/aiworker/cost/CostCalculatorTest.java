package com.aiworker.cost;

import com.aiworker.cost.model.CostAmount;
import com.aiworker.cost.model.CostStatus;
import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.model.UsageTokens;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CostCalculatorTest {

    private final CostCalculator calculator = new CostCalculator();

    @Test
    void pricedUsageProducesEstimatedAmounts() {
        PriceVersionEntity price = price("dashscope", "qwen-max", "CNY",
                "2.4", "9.6", "0.6", "3.0", "1.2");

        CostAmount amount = calculator.calculate(
                new UsageTokens(1_000_000, 500_000, 200_000, 100_000, 50_000), price);

        assertEquals(CostStatus.ESTIMATED, amount.status());
        assertEquals("CNY", amount.currency());
        assertEquals(new BigDecimal("2.400000"), amount.input());
        assertEquals(new BigDecimal("4.800000"), amount.output());
        assertEquals(new BigDecimal("0.120000"), amount.cacheRead());
        assertEquals(new BigDecimal("0.300000"), amount.cacheWrite());
        assertEquals(new BigDecimal("0.060000"), amount.reasoning());
        assertEquals(new BigDecimal("7.680000"), amount.total());
        assertEquals(11L, amount.priceVersionId());
    }

    @Test
    void missingPriceIsUnknownAndNeverZero() {
        CostAmount amount = calculator.calculate(new UsageTokens(100, 100, 0, 0, 0), null);

        assertEquals(CostStatus.UNKNOWN, amount.status());
        assertNull(amount.total(), "unknown cost must stay null, not zero");
        assertNull(amount.currency());
        assertNull(amount.input());
        assertNull(amount.priceVersionId());
    }

    @Test
    void reportedAmountWins() {
        CostAmount amount = calculator.reported(new BigDecimal("1.234567"), "USD");

        assertEquals(CostStatus.REPORTED, amount.status());
        assertEquals("USD", amount.currency());
        assertEquals(new BigDecimal("1.234567"), amount.total());
    }

    @Test
    void negativeTokensAreRejectedWithActualValue() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> calculator.calculate(new UsageTokens(-1, 5, 0, 0, 0), null));

        assertTrue(ex.getMessage().contains("prompt=-1"), ex.getMessage());
    }

    @Test
    void nullPriceFieldsAreTreatedAsZero() {
        PriceVersionEntity price = price("p", "m", "CNY", "1", "2", "0", "0", "0");
        price.setCacheReadPricePerM(null);

        CostAmount amount = calculator.calculate(
                new UsageTokens(1_000_000, 1_000_000, 1_000_000, 0, 0), price);

        assertEquals(new BigDecimal("0.000000"), amount.cacheRead());
        assertEquals(new BigDecimal("3.000000"), amount.total());
    }

    private static PriceVersionEntity price(String provider, String model, String currency,
                                            String input, String output, String cacheRead,
                                            String cacheWrite, String reasoning) {
        PriceVersionEntity p = new PriceVersionEntity();
        p.setId(11L);
        p.setProvider(provider);
        p.setModel(model);
        p.setCurrency(currency);
        p.setInputPricePerM(new BigDecimal(input));
        p.setOutputPricePerM(new BigDecimal(output));
        p.setCacheReadPricePerM(new BigDecimal(cacheRead));
        p.setCacheWritePricePerM(new BigDecimal(cacheWrite));
        p.setReasoningPricePerM(new BigDecimal(reasoning));
        return p;
    }
}
