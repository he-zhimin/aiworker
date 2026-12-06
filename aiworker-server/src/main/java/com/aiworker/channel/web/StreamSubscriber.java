package com.aiworker.channel.web;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * One SSE subscriber with its own bounded queue and drain worker.
 * <p>
 * Broadcast paths only {@link #enqueue} (an O(1) operation under the
 * RunState lock); the blocking {@code emitter.send} runs on this
 * subscriber's virtual thread. A slow or stalled client therefore delays
 * only itself — previously one non-reading socket stalled every other
 * subscriber of the same conversation because {@code send} happened inline
 * while holding {@code state.lock}.
 *
 * <h2>Drop policy</h2>
 * Control events ({@code done}, {@code error}, tool/approval lifecycle,
 * {@code message_start}, {@code iteration_*}, …) are never dropped while
 * the subscriber is alive: when the queue is full they evict the oldest
 * droppable event. Pure incremental events ({@link #DROPPABLE}) are
 * discarded once the queue is full and counted. If a control event finds
 * nothing droppable to evict (a pathological control-only backlog), the
 * subscriber is evicted — the client reconnects and replays from its
 * {@code lastEventId}, which is strictly better than serving arbitrarily
 * stale control state.
 * <p>
 * When {@code async == false} the subscriber falls back to the legacy
 * inline send (used as a rollback switch and by synchronous unit tests).
 */
final class StreamSubscriber implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(StreamSubscriber.class);

    /**
     * High-frequency incremental events. Losing one is recoverable — the
     * next delta carries the rest of the text — so these are the only
     * events dropped when a subscriber falls behind.
     */
    private static final Set<String> DROPPABLE = Set.of(
            "content_delta",
            "thinking_delta",
            "tool_result_chunk",
            "tool_call_progress",
            "heartbeat");

    private record Event(String name, String json, Long id, boolean droppable) {}

    private final SseEmitter emitter;
    private final String conversationId;
    private final int capacity;
    private final boolean async;
    private final MeterRegistry meterRegistry;
    private final Consumer<StreamSubscriber> onClosed;

    /** Guarded by {@code this}. */
    private final ArrayDeque<Event> queue = new ArrayDeque<>();
    /** Queue depth mirrored outside the monitor for cheap polling. */
    private final AtomicInteger depth = new AtomicInteger();

    /** Guarded by {@code this}. */
    private boolean closed;
    /** Guarded by {@code this}. Complete the emitter once the queue drains. */
    private boolean completeAfterDrain;
    /** Guarded by {@code this}. True while a send is in flight. */
    private boolean sending;

    /** Drain worker; null in inline (non-async) mode. */
    private final Thread worker;

    StreamSubscriber(SseEmitter emitter,
                     String conversationId,
                     int capacity,
                     boolean async,
                     MeterRegistry meterRegistry,
                     Consumer<StreamSubscriber> onClosed) {
        this.emitter = emitter;
        this.conversationId = conversationId;
        this.capacity = Math.max(1, capacity);
        this.async = async;
        this.meterRegistry = meterRegistry;
        this.onClosed = onClosed;
        this.worker = async
                ? Thread.ofVirtual()
                        .name("sse-sub-" + conversationId + "-" + Integer.toHexString(System.identityHashCode(this)))
                        .start(this::drainLoop)
                : null;
    }

    SseEmitter emitter() {
        return emitter;
    }

    int depth() {
        return depth.get();
    }

    /**
     * Enqueue one live event.
     *
     * @return {@code false} only when this subscriber is gone (dead socket or
     *         evicted) and must be removed from the broadcast list. A dropped
     *         delta still returns {@code true} — the subscriber is healthy.
     */
    boolean enqueue(String name, String json, Long id) {
        if (!async) {
            try {
                send(name, json, id);
                return true;
            } catch (IOException | IllegalStateException e) {
                log.debug("Removing dead subscriber for {} while sending {}: {}",
                        conversationId, name, e.getMessage());
                return false;
            }
        }
        boolean evicted;
        synchronized (this) {
            if (closed) return false;
            evicted = !offerLocked(new Event(name, json, id, DROPPABLE.contains(name)));
            if (evicted) {
                closed = true;
                queue.clear();
                depth.set(0);
            }
            notifyAll();
        }
        if (evicted) {
            count("evicted", null);
            log.warn("[SSE] Subscriber for {} evicted: {} control events queued with nothing droppable",
                    conversationId, capacity);
            completeQuietly();
            // Deliberately no onClosed callback here: eviction happens on the
            // broadcast thread while it iterates the subscriber list. The
            // caller removes this subscriber when enqueue() returns false.
            return false;
        }
        return true;
    }

    /**
     * Enqueue a replayed buffer event. Replay bypasses the capacity check —
     * the backlog is exactly the run's buffer (bounded by
     * {@code MAX_BUFFER_SIZE}) and dropping replayed state would corrupt the
     * transcript the client is reconnecting to rebuild.
     */
    boolean enqueueReplay(String name, String json, long id) {
        if (!async) {
            try {
                send(name, json, id);
                return true;
            } catch (IOException | IllegalStateException e) {
                log.debug("Replay failed for reconnecting client on {}: {}", conversationId, e.getMessage());
                return false;
            }
        }
        synchronized (this) {
            if (closed) return false;
            queue.addLast(new Event(name, json, id, false));
            depth.incrementAndGet();
            notifyAll();
        }
        return true;
    }

    /** Must be called while holding {@code this}. */
    private boolean offerLocked(Event ev) {
        if (queue.size() < capacity) {
            queue.addLast(ev);
            depth.incrementAndGet();
            return true;
        }
        if (ev.droppable()) {
            count("dropped", ev.name());
            return true;
        }
        // Control event: evict the oldest droppable entry to make room.
        Iterator<Event> it = queue.iterator();
        while (it.hasNext()) {
            Event oldest = it.next();
            if (oldest.droppable()) {
                it.remove();
                depth.decrementAndGet();
                count("dropped", oldest.name());
                queue.addLast(ev);
                depth.incrementAndGet();
                return true;
            }
        }
        return false;
    }

    /**
     * Complete the emitter once every queued event has been sent. Used by
     * controller completion paths so a queued {@code done} cannot be lost to
     * a race with {@code emitter.complete()}.
     */
    void completeAfterDrain() {
        if (!async) {
            completeQuietly();
            return;
        }
        synchronized (this) {
            if (closed) return;
            completeAfterDrain = true;
            notifyAll();
        }
    }

    /** Stop the worker and drop anything still queued. Does not complete the emitter. */
    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            completeAfterDrain = false;
            queue.clear();
            depth.set(0);
            notifyAll();
        }
    }

    /** True once the queue is empty and no send is in flight. Test/diagnostics. */
    boolean isIdle() {
        synchronized (this) {
            return queue.isEmpty() && !sending;
        }
    }

    private void drainLoop() {
        while (true) {
            Event ev;
            boolean completeNow = false;
            synchronized (this) {
                while (!closed && queue.isEmpty() && !completeAfterDrain) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        closed = true;
                    }
                }
                if (closed) return;
                ev = queue.pollFirst();
                if (ev != null) {
                    depth.decrementAndGet();
                    sending = true;
                } else {
                    closed = true;
                    completeNow = true;
                }
            }
            if (completeNow) {
                completeQuietly();
                onClosed.accept(this);
                return;
            }
            try {
                send(ev.name(), ev.json(), ev.id());
            } catch (IOException | IllegalStateException e) {
                log.debug("Subscriber for {} dropped while sending {}: {}",
                        conversationId, ev.name(), e.getMessage());
                close();
                onClosed.accept(this);
                return;
            } finally {
                synchronized (this) {
                    sending = false;
                }
            }
        }
    }

    private void send(String name, String json, Long id) throws IOException {
        SseEmitter.SseEventBuilder builder = SseEmitter.event().name(name).data(json);
        if (id != null) {
            builder.id(String.valueOf(id));
        }
        emitter.send(builder);
    }

    private void completeQuietly() {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Container already completed the response.
        }
    }

    private void count(String kind, String eventName) {
        if (meterRegistry == null) return;
        if (eventName == null) {
            meterRegistry.counter("aiworker.sse.subscriber." + kind).increment();
        } else {
            meterRegistry.counter("aiworker.sse.subscriber." + kind, "event", eventName).increment();
        }
    }
}