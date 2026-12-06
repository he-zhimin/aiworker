package com.aiworker.channel.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * P5 SLO: {@code aiworker.chat.ttft} is recorded exactly once per run, on the
 * first token — the metric the load-test gate reads for TTFT P50/P95.
 */
class ChatStreamTrackerTtftMetricTest {

    @Test
    @DisplayName("first token records one TTFT sample; repeats are ignored")
    void recordsSingleTtftSample() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatStreamTracker tracker = new ChatStreamTracker(new ObjectMapper());
        tracker.setMeterRegistryForTesting(registry);
        tracker.register("conv-ttft");

        tracker.markFirstTokenReceived("conv-ttft");
        tracker.markFirstTokenReceived("conv-ttft");

        var timer = registry.find("aiworker.chat.ttft").timer();
        assertNotNull(timer, "TTFT timer must be registered");
        assertEquals(1, timer.count());
    }

    @Test
    @DisplayName("marking an unknown conversation does not record or throw")
    void unknownConversationIsIgnored() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatStreamTracker tracker = new ChatStreamTracker(new ObjectMapper());
        tracker.setMeterRegistryForTesting(registry);

        tracker.markFirstTokenReceived("conv-missing");

        assertEquals(null, registry.find("aiworker.chat.ttft").timer());
    }

    @Test
    @DisplayName("no meter registry bound (unit wiring) is a silent no-op")
    void noRegistryIsNoOp() {
        ChatStreamTracker tracker = new ChatStreamTracker(new ObjectMapper());
        tracker.register("conv-plain");
        tracker.markFirstTokenReceived("conv-plain");
    }
}