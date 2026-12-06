package com.aiworker.channel.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatStreamTrackerEventStoreTest {

    private static ChatStreamTracker newTracker() {
        return new ChatStreamTracker(new ObjectMapper());
    }

    @Test
    @DisplayName("every buffered event is cloned into the event store with its SSE id")
    void broadcastPersistsSeqAlignedWithSseId() {
        ChatStreamTracker tracker = newTracker();
        ChatEventStore store = mock(ChatEventStore.class);
        tracker.setEventStore(store);
        tracker.register("c-persist");

        tracker.broadcast("c-persist", "content_delta", "{\"delta\":\"a\"}");
        tracker.broadcast("c-persist", "content_delta", "{\"delta\":\"b\"}");

        verify(store).append("c-persist", 1L, "content_delta", "{\"delta\":\"a\"}");
        verify(store).append("c-persist", 2L, "content_delta", "{\"delta\":\"b\"}");
    }

    @Test
    @DisplayName("heartbeats stay in-memory only")
    void heartbeatIsNotPersisted() {
        ChatStreamTracker tracker = newTracker();
        ChatEventStore store = mock(ChatEventStore.class);
        tracker.setEventStore(store);
        tracker.register("c-heart");

        tracker.broadcast("c-heart", "heartbeat", "{}");

        verify(store, never()).append(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("finished run replays from the store when no RunState exists locally")
    void attachFromStoreReplaysFinishedRun() throws Exception {
        ChatStreamTracker tracker = newTracker();
        ChatEventStore store = mock(ChatEventStore.class);
        when(store.isEnabled()).thenReturn(true);
        when(store.loadAfter("c-remote", 0L, 5000)).thenReturn(List.of(
                new ChatEventStore.StoredEvent(1, "content_delta", "{\"delta\":\"hello\"}"),
                new ChatEventStore.StoredEvent(2, "done", "{\"status\":\"completed\"}")));
        tracker.setEventStore(store);

        CapturingEmitter emitter = new CapturingEmitter();
        boolean attached = tracker.attachFromStore("c-remote", emitter, 0L);

        assertTrue(attached);
        awaitEvents(emitter, 2);
        assertEquals("content_delta", emitter.events.get(0).get("event"));
        assertEquals("{\"delta\":\"hello\"}", emitter.events.get(0).get("data"));
        assertEquals("done", emitter.events.get(1).get("event"));
    }

    @Test
    @DisplayName("store fallback is skipped when this node owns the run")
    void localRunTakesPrecedenceOverStore() {
        ChatStreamTracker tracker = newTracker();
        ChatEventStore store = mock(ChatEventStore.class);
        when(store.isEnabled()).thenReturn(true);
        tracker.setEventStore(store);
        tracker.register("c-local");

        assertFalse(tracker.attachFromStore("c-local", new CapturingEmitter(), 0L));
        verify(store, never()).loadAfter(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    @DisplayName("no persisted events means no fallback")
    void emptyStoreReturnsFalse() {
        ChatStreamTracker tracker = newTracker();
        ChatEventStore store = mock(ChatEventStore.class);
        when(store.isEnabled()).thenReturn(true);
        when(store.loadAfter("c-empty", 0L, 5000)).thenReturn(List.of());
        tracker.setEventStore(store);

        assertFalse(tracker.attachFromStore("c-empty", new CapturingEmitter(), 0L));
    }

    // ------------------------------------------------------------------

    private static void awaitEvents(CapturingEmitter emitter, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2000;
        while (emitter.events.size() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        assertTrue(emitter.events.size() >= expected,
                "expected " + expected + " events, got " + emitter.events.size());
    }

    private static final class CapturingEmitter extends SseEmitter {
        final List<Map<String, String>> events = new CopyOnWriteArrayList<>();

        CapturingEmitter() {
            super(60_000L);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            Set<ResponseBodyEmitter.DataWithMediaType> entries = builder.build();
            String name = null;
            String payload = null;
            boolean expectPayload = false;
            for (ResponseBodyEmitter.DataWithMediaType d : entries) {
                Object obj = d.getData();
                if (!(obj instanceof String text)) continue;
                if (text.contains("event:") && text.contains("data:")) {
                    int evStart = text.indexOf("event:") + "event:".length();
                    int evEnd = text.indexOf('\n', evStart);
                    if (evEnd < 0) evEnd = text.length();
                    name = text.substring(evStart, evEnd).trim();
                    expectPayload = true;
                } else if (expectPayload && payload == null && !text.equals("\n\n")) {
                    payload = text;
                    expectPayload = false;
                }
            }
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("event", name != null ? name : "");
            entry.put("data", payload != null ? payload : "");
            events.add(entry);
        }
    }
}