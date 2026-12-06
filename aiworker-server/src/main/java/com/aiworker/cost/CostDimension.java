package com.aiworker.cost;

import java.util.Locale;

/** Aggregation dimension for cost reports. */
public enum CostDimension {
    DAY,
    WORKFLOW,
    RUN,
    NODE,
    PROVIDER_MODEL;

    public static CostDimension parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("cost report dimension is required: dimension=" + value);
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown cost report dimension: dimension=" + value);
        }
    }

    /** True when rows come from the run cost roll-up rather than raw telemetry. */
    public boolean fromRunCosts() {
        return this == DAY || this == WORKFLOW || this == RUN;
    }
}
