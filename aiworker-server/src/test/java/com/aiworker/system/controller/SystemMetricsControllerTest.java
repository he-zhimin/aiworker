package com.aiworker.system.controller;

import com.aiworker.channel.web.ChatStreamTracker;
import com.aiworker.common.observability.ToolCallMetrics;
import com.aiworker.common.observability.TraceContext;
import com.aiworker.common.result.R;
import com.aiworker.llm.failover.AvailableProviderPool;
import com.aiworker.llm.failover.AvailableProviderPool.RemovalReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SystemMetricsControllerTest {

    private SimpleMeterRegistry registry;
    private ChatStreamTracker streamTracker;
    private AvailableProviderPool providerPool;
    private SystemMetricsController controller;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        streamTracker = mock(ChatStreamTracker.class);
        providerPool = mock(AvailableProviderPool.class);
        controller = new SystemMetricsController(registry, streamTracker, providerPool);
    }

    @AfterEach
    void tearDown() {
        TraceContext.clear();
        registry.close();
    }

    @Test
    @DisplayName("Summary aggregates runs, queue gauge, providers and tool counters")
    void aggregatesEverything() {
        when(streamTracker.getAllSnapshot()).thenReturn(List.of(
                mock(ChatStreamTracker.RunSnapshot.class),
                mock(ChatStreamTracker.RunSnapshot.class)));
        HashMap<String, RemovalReason> pool = new HashMap<>();
        pool.put("openai", null);
        when(providerPool.snapshot()).thenReturn(pool);
        registry.gauge("aiworker.chat.queue.size", 4);
        registry.gauge("aiworker.chat.active", 2);
        Counter.builder(ToolCallMetrics.METRIC).tag("result", "success").register(registry).increment(8);
        Counter.builder(ToolCallMetrics.METRIC).tag("result", "failure").register(registry).increment(2);
        TraceContext.set("metrics-trace-1");

        R<SystemMetricsController.MetricsSummary> r = controller.summary();

        assertNotNull(r.getData());
        SystemMetricsController.MetricsSummary s = r.getData();
        assertEquals("metrics-trace-1", s.traceId());
        assertEquals(2, s.activeRuns());
        assertEquals(4, s.queuedRuns());
        assertEquals(2, s.admittedTurns());
        assertEquals(1, s.availableProviders());
        assertEquals(10, s.toolCalls());
        assertEquals(2, s.toolErrors());
        assertEquals(0.2d, s.toolErrorRate(), 1e-9);
    }

    @Test
    @DisplayName("Zero tool calls yields a 0 error rate instead of NaN")
    void zeroToolCalls() {
        when(streamTracker.getAllSnapshot()).thenReturn(List.of());
        when(providerPool.snapshot()).thenReturn(new HashMap<>());

        SystemMetricsController.MetricsSummary s = controller.summary().getData();

        assertEquals(0, s.toolCalls());
        assertEquals(0d, s.toolErrorRate(), 1e-9);
        assertEquals(0, s.queuedRuns());
        assertEquals(0, s.admittedTurns());
    }
}