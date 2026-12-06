package com.aiworker.common.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Metrics;

/**
 * Tool-call outcome counters ({@code aiworker.tool.calls{result=success|failure}}).
 * <p>
 * Registered on Micrometer's global composite registry so the counters are
 * available to Spring Boot's registry without threading a {@code MeterRegistry}
 * through the seven {@code ToolExecutionExecutor} constructors.
 */
public final class ToolCallMetrics {

    public static final String METRIC = "aiworker.tool.calls";
    private static final Counter SUCCESS = Counter.builder(METRIC)
            .tag("result", "success")
            .description("Tool executions that returned normally")
            .register(Metrics.globalRegistry);
    private static final Counter FAILURE = Counter.builder(METRIC)
            .tag("result", "failure")
            .description("Tool executions that threw or timed out")
            .register(Metrics.globalRegistry);

    private ToolCallMetrics() {
    }

    public static void recordSuccess() {
        SUCCESS.increment();
    }

    public static void recordFailure() {
        FAILURE.increment();
    }
}