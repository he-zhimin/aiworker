package com.aiworker.system.controller;

import com.aiworker.channel.web.ChatStreamTracker;
import com.aiworker.common.observability.ToolCallMetrics;
import com.aiworker.common.observability.TraceContext;
import com.aiworker.common.result.R;
import com.aiworker.llm.failover.AvailableProviderPool;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One-screen runtime summary for operators: what is running now, how much is
 * queued, and the tool error rate since startup.
 * <p>
 * Counters are node-local (per process). In a multi-node deployment query each
 * node, or scrape {@code /actuator/metrics} instead.
 */
@Tag(name = "System Metrics")
@RestController
@RequestMapping("/api/v1/system")
@RequiredArgsConstructor
public class SystemMetricsController {

    private final MeterRegistry meterRegistry;
    private final ChatStreamTracker streamTracker;
    private final AvailableProviderPool providerPool;

    @Operation(summary = "Runtime metrics summary")
    @GetMapping("/metrics/summary")
    public R<MetricsSummary> summary() {
        long toolCalls = 0;
        long toolErrors = 0;
        for (Counter counter : meterRegistry.find(ToolCallMetrics.METRIC).counters()) {
            long count = (long) counter.count();
            toolCalls += count;
            if ("failure".equals(counter.getId().getTag("result"))) {
                toolErrors += count;
            }
        }
        double errorRate = toolCalls == 0 ? 0d : (double) toolErrors / toolCalls;

        return R.ok(new MetricsSummary(
                TraceContext.current(),
                streamTracker.getAllSnapshot().size(),
                (int) gauge("aiworker.chat.queue.size"),
                (int) gauge("aiworker.chat.active"),
                providerPool.snapshot().size(),
                toolCalls,
                toolErrors,
                errorRate));
    }

    private double gauge(String name) {
        Gauge gauge = meterRegistry.find(name).gauge();
        return gauge != null && !Double.isNaN(gauge.value()) ? gauge.value() : 0d;
    }

    public record MetricsSummary(
            String traceId,
            int activeRuns,
            int queuedRuns,
            int admittedTurns,
            int availableProviders,
            long toolCalls,
            long toolErrors,
            double toolErrorRate
    ) {}
}