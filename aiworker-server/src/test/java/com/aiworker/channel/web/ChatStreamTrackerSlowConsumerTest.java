package com.aiworker.channel.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P1 — the per-subscriber queue must isolate a slow client: one socket that
 * never reads can no longer stall broadcasts to the rest of the conversation,
 * and control events must survive a saturated queue.
 */
class ChatStreamTrackerSlowConsumerTest {

    private static String eventName(SseEmitter.SseEventBuilder builder) {
        for (ResponseBodyEmitter.DataWithMediaType entry : builder.build()) {
            if (entry.getData() instanceof String text) {
                int start = text.indexOf("event:");
                if (start >= 0) {
                    int end = text.indexOf('\n', start);
                    return text.substring(start + "event:".length(), end < 0 ? text.length() : end).trim();
                }
            }
        }
        return "";
    }

    /** Records names immediately — used as the healthy subscriber. */
    private static final class CapturingEmitter extends SseEmitter {
        final List<String> names = new CopyOnWriteArrayList<>();

        CapturingEmitter() {
            super(60_000L);
        }

        @Override
        public void send(SseEventBuilder builder) {
            names.add(eventName(builder));
        }
    }

    /** Blocks every send until released, simulating a client that stopped reading. */
    private static final class BlockingEmitter extends SseEmitter {
        final List<String> names = new CopyOnWriteArrayList<>();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        BlockingEmitter() {
            super(60_000L);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("slow client test timeout");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            names.add(eventName(builder));
        }
    }

    private static ChatStreamTracker newTracker() {
        return new ChatStreamTracker(new ObjectMapper());
    }

    @Test
    @DisplayName("A blocked subscriber does not delay other subscribers")
    void slowSubscriberDoesNotBlockOthers() throws Exception {
        ChatStreamTracker tracker = newTracker();
        tracker.setSubscriberQueueCapacity(256);
        String cid = "slow-isolation";
        tracker.register(cid);

        BlockingEmitter slow = new BlockingEmitter();
        CapturingEmitter fast = new CapturingEmitter();
        tracker.attach(cid, slow);
        tracker.attach(cid, fast);
        tracker.broadcast(cid, "content_delta", "{\"text\":\"warmup\"}");
        assertTrue(slow.entered.await(1000, TimeUnit.MILLISECONDS),
                "slow subscriber should be stuck in its first send");

        long start = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            tracker.broadcast(cid, "content_delta", "{\"text\":\"" + i + "\"}");
        }
        long broadcastMs = (System.nanoTime() - start) / 1_000_000;

        long deadline = System.currentTimeMillis() + 2000;
        while (fast.names.size() < 101 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        long totalMs = (System.nanoTime() - start) / 1_000_000;

        assertEquals(101, fast.names.size(), "healthy subscriber must receive every delta");
        assertTrue(broadcastMs < 200,
                "broadcast path must not block on the slow socket (took " + broadcastMs + "ms)");
        assertTrue(totalMs < 1000,
                "healthy subscriber delivery must not wait for the slow client (took " + totalMs + "ms)");

        slow.release.countDown();
    }

    @Test
    @DisplayName("Control events survive a saturated queue; deltas are dropped")
    void controlEventsSurviveSaturatedQueue() throws Exception {
        ChatStreamTracker tracker = newTracker();
        tracker.setSubscriberQueueCapacity(4);
        String cid = "control-survives";
        tracker.register(cid);

        BlockingEmitter slow = new BlockingEmitter();
        tracker.attach(cid, slow);
        tracker.broadcast(cid, "content_delta", "{\"text\":\"warmup\"}");
        assertTrue(slow.entered.await(1000, TimeUnit.MILLISECONDS));

        for (int i = 0; i < 40; i++) {
            tracker.broadcast(cid, "content_delta", "{\"text\":\"" + i + "\"}");
        }
        tracker.broadcast(cid, "tool_approval_requested", "{\"toolCallId\":\"call-1\"}");
        tracker.broadcast(cid, "done", "{\"status\":\"completed\"}");

        slow.release.countDown();
        assertTrue(tracker.awaitSubscriberIdle(cid, 3000), "queue should drain after release");

        assertTrue(slow.names.contains("tool_approval_requested"),
                "approval request must not be dropped");
        assertTrue(slow.names.contains("done"), "done must not be dropped");
        assertTrue(slow.names.size() < 42,
                "some deltas should have been dropped under backpressure, saw " + slow.names.size());
    }

    @Test
    @DisplayName("Subscriber is evicted when only control events back up")
    void evictsSubscriberWhenControlOnlyBacklogOverflows() throws Exception {
        ChatStreamTracker tracker = newTracker();
        tracker.setSubscriberQueueCapacity(2);
        String cid = "evict-control";
        tracker.register(cid);

        BlockingEmitter slow = new BlockingEmitter();
        tracker.attach(cid, slow);
        tracker.broadcast(cid, "message_start", "{}");
        assertTrue(slow.entered.await(1000, TimeUnit.MILLISECONDS));
        assertEquals(1, tracker.getAllSnapshot().get(0).subscriberCount());

        // One send in flight + two queued control events fills every slot;
        // the next control event has nothing droppable to evict.
        tracker.broadcast(cid, "iteration_start", "{}");
        tracker.broadcast(cid, "iteration_end", "{}");
        tracker.broadcast(cid, "phase", "{}");

        long deadline = System.currentTimeMillis() + 2000;
        while (tracker.getAllSnapshot().get(0).subscriberCount() > 0
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(0, tracker.getAllSnapshot().get(0).subscriberCount(),
                "saturated control backlog must evict the subscriber for reconnect replay");

        slow.release.countDown();
    }

    @Test
    @DisplayName("Detach stops the subscriber worker")
    void detachStopsWorker() throws Exception {
        ChatStreamTracker tracker = newTracker();
        String cid = "detach";
        tracker.register(cid);

        CapturingEmitter emitter = new CapturingEmitter();
        tracker.attach(cid, emitter);
        tracker.detach(cid, emitter);
        assertEquals(0, tracker.getAllSnapshot().get(0).subscriberCount());

        tracker.broadcast(cid, "content_delta", "{\"text\":\"after-detach\"}");
        Thread.sleep(50);
        assertTrue(emitter.names.isEmpty(), "detached emitter must not receive events");
    }
}