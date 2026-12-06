package com.aiworker.channel;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.concurrent.Semaphore;

/**
 * Admission control for chat turns (Web console, WebChat widget, channel
 * replay). Two independent limits:
 *
 * <ul>
 *   <li><b>Global</b> — total turns running on this JVM. Protects the model
 *       upstream, the Hikari pool and the heap from a traffic spike.</li>
 *   <li><b>Per owner</b> — one user/visitor cannot occupy every slot. Owner
 *       semaphores live in a bounded Caffeine cache so long-lived instances do
 *       not accumulate one entry per historical user.</li>
 * </ul>
 *
 * <p>Two admission flavours:
 * <ul>
 *   <li>{@link #tryAcquire(String)} — fail-fast, used by IM channels and the
 *       approval continuation path where the caller has no SSE channel to
 *       report queue position on.</li>
 *   <li>{@link #acquire(String, Duration, BooleanSupplier, Consumer)} — bounded
 *       FIFO wait used by the Web console, which can surface "N turns ahead"
 *       plus an estimated wait while it waits. Per-owner limits still reject
 *       immediately; only the global limit queues.</li>
 * </ul>
 *
 * <p>Callers must close the returned {@link Permit} exactly once when the
 * turn's emitter finishes.
 */
@Component
public class ChatConcurrencyGuard {

    private static final String ANONYMOUS = "anonymous";
    private static final long DEFAULT_TURN_NANOS = TimeUnit.SECONDS.toNanos(20);
    private static final long MIN_TURN_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final long MAX_TURN_NANOS = TimeUnit.SECONDS.toNanos(120);

    private final int maxConcurrent;
    private final int maxPerOwner;
    private final int queueCapacity;
    private final long pollMillis;
    private final Semaphore global;
    private final Cache<String, Semaphore> ownerPermits;

    private final Lock queueLock = new ReentrantLock(true);
    private final Condition capacityFreed = queueLock.newCondition();
    private final Deque<Ticket> waiting = new ArrayDeque<>();
    private final AtomicLong ticketSeq = new AtomicLong();
    private final AtomicInteger queuedCount = new AtomicInteger();
    /** EWMA of admitted-turn wall time, used only for the waiting estimate. */
    private final AtomicLong turnNanosEwma = new AtomicLong(DEFAULT_TURN_NANOS);

    private final Counter rejectedGlobal;
    private final Counter rejectedOwner;
    private final Counter rejectedQueueTimeout;
    private final Counter rejectedQueueFull;

    public ChatConcurrencyGuard(
            @Value("${aiworker.chat.concurrency.max-concurrent:64}") int maxConcurrent,
            @Value("${aiworker.chat.concurrency.max-per-owner:4}") int maxPerOwner,
            @Value("${aiworker.chat.concurrency.queue-capacity:256}") int queueCapacity,
            @Value("${aiworker.chat.concurrency.queue-poll-ms:500}") long pollMillis,
            MeterRegistry meterRegistry) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("aiworker.chat.concurrency.max-concurrent must be >= 1");
        }
        if (maxPerOwner < 1) {
            throw new IllegalArgumentException("aiworker.chat.concurrency.max-per-owner must be >= 1");
        }
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("aiworker.chat.concurrency.queue-capacity must be >= 1");
        }
        if (pollMillis < 1) {
            throw new IllegalArgumentException("aiworker.chat.concurrency.queue-poll-ms must be >= 1");
        }
        this.maxConcurrent = maxConcurrent;
        this.maxPerOwner = maxPerOwner;
        this.queueCapacity = queueCapacity;
        this.pollMillis = pollMillis;
        this.global = new Semaphore(maxConcurrent, true);
        this.ownerPermits = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterAccess(Duration.ofMinutes(30))
                .build();
        Gauge.builder("aiworker.chat.active", global,
                        s -> (double) (maxConcurrent - s.availablePermits()))
                .description("Chat turns currently admitted on this node")
                .register(meterRegistry);
        Gauge.builder("aiworker.chat.queue.size", queuedCount, AtomicInteger::doubleValue)
                .description("Chat turns waiting for a global admission slot")
                .register(meterRegistry);
        this.rejectedGlobal = Counter.builder("aiworker.chat.rejected")
                .tag("reason", "global")
                .description("Chat turns rejected by the global concurrency limit")
                .register(meterRegistry);
        this.rejectedOwner = Counter.builder("aiworker.chat.rejected")
                .tag("reason", "owner")
                .description("Chat turns rejected by a per-owner concurrency limit")
                .register(meterRegistry);
        this.rejectedQueueTimeout = Counter.builder("aiworker.chat.rejected")
                .tag("reason", "queue_timeout")
                .description("Chat turns that gave up waiting for a global slot")
                .register(meterRegistry);
        this.rejectedQueueFull = Counter.builder("aiworker.chat.rejected")
                .tag("reason", "queue_full")
                .description("Chat turns rejected because the wait queue was full")
                .register(meterRegistry);
    }

    /**
     * Try to admit one turn for {@code owner} without waiting.
     *
     * @return a permit that must be closed when the turn ends, or {@code null}
     *         when either limit is exhausted
     */
    public Permit tryAcquire(String owner) {
        String key = owner == null || owner.isBlank() ? ANONYMOUS : owner;
        Semaphore ownerSemaphore = ownerSemaphore(key);
        if (!ownerSemaphore.tryAcquire()) {
            rejectedOwner.increment();
            return null;
        }
        if (!global.tryAcquire()) {
            ownerSemaphore.release();
            rejectedGlobal.increment();
            return null;
        }
        return permitFor(ownerSemaphore);
    }

    /**
     * Admit one turn for {@code owner}, waiting in FIFO order for a global slot
     * for at most {@code maxWait}. The per-owner limit is still fail-fast: an
     * owner already at its limit is rejected instead of queueing.
     *
     * @param owner      requester identity; blank falls back to a shared bucket
     * @param maxWait    upper bound on the queue wait; {@code null} means no wait
     * @param cancelled  polled every iteration; returning {@code true} abandons
     *                   the wait (client disconnected while queued)
     * @param onWaiting  invoked with the current queue position roughly every
     *                   {@code queue-poll-ms}; may be {@code null}
     * @return an admitted permit, or {@code null} when rejected, timed out or
     *         cancelled
     */
    public Permit acquire(String owner, Duration maxWait, BooleanSupplier cancelled,
                          Consumer<QueueStatus> onWaiting) throws InterruptedException {
        String key = owner == null || owner.isBlank() ? ANONYMOUS : owner;
        Semaphore ownerSemaphore = ownerSemaphore(key);
        if (!ownerSemaphore.tryAcquire()) {
            rejectedOwner.increment();
            return null;
        }

        boolean admitted = false;
        try {
            Ticket ticket = new Ticket(ticketSeq.incrementAndGet());
            queueLock.lock();
            try {
                if (waiting.size() >= queueCapacity) {
                    rejectedQueueFull.increment();
                    return null;
                }
                waiting.addLast(ticket);
                queuedCount.set(waiting.size());
            } finally {
                queueLock.unlock();
            }

            long waitNanos = maxWait == null ? 0L : Math.max(0L, maxWait.toNanos());
            long deadline = System.nanoTime() + waitNanos;
            try {
                while (true) {
                    QueueStatus status;
                    queueLock.lock();
                    try {
                        if (cancelled != null && cancelled.getAsBoolean()) {
                            removeWaiting(ticket);
                            return null;
                        }
                        int ahead = indexOf(ticket);
                        if (ahead == 0 && global.tryAcquire()) {
                            waiting.removeFirst();
                            queuedCount.set(waiting.size());
                            admitted = true;
                            return permitFor(ownerSemaphore);
                        }
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) {
                            removeWaiting(ticket);
                            rejectedQueueTimeout.increment();
                            return null;
                        }
                        status = new QueueStatus(ahead, waiting.size(), estimateWaitMillis(ahead));
                        capacityFreed.awaitNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(pollMillis)));
                    } finally {
                        queueLock.unlock();
                    }
                    if (onWaiting != null) {
                        onWaiting.accept(status);
                    }
                }
            } catch (InterruptedException e) {
                queueLock.lock();
                try {
                    removeWaiting(ticket);
                } finally {
                    queueLock.unlock();
                }
                throw e;
            }
        } finally {
            if (!admitted) {
                ownerSemaphore.release();
            }
        }
    }

    public int maxConcurrent() {
        return maxConcurrent;
    }

    public int maxPerOwner() {
        return maxPerOwner;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    private Semaphore ownerSemaphore(String key) {
        return ownerPermits.get(key, k -> new Semaphore(maxPerOwner, true));
    }

    private Permit permitFor(Semaphore ownerSemaphore) {
        long startNanos = System.nanoTime();
        return new Permit(() -> {
            ownerSemaphore.release();
            global.release();
            recordTurnDuration(System.nanoTime() - startNanos);
            signalCapacityFreed();
        });
    }

    private void removeWaiting(Ticket ticket) {
        waiting.remove(ticket);
        queuedCount.set(waiting.size());
    }

    private int indexOf(Ticket ticket) {
        int i = 0;
        for (Ticket t : waiting) {
            if (t == ticket) {
                return i;
            }
            i++;
        }
        return -1;
    }

    private long estimateWaitMillis(int ahead) {
        long avg = Math.max(MIN_TURN_NANOS, Math.min(MAX_TURN_NANOS, turnNanosEwma.get()));
        long estimate = (ahead + 1L) * avg / maxConcurrent;
        return TimeUnit.NANOSECONDS.toMillis(estimate);
    }

    private void recordTurnDuration(long elapsedNanos) {
        long clamped = Math.max(MIN_TURN_NANOS, Math.min(MAX_TURN_NANOS, elapsedNanos));
        turnNanosEwma.updateAndGet(prev -> (prev * 4 + clamped) / 5);
    }

    private void signalCapacityFreed() {
        queueLock.lock();
        try {
            capacityFreed.signalAll();
        } finally {
            queueLock.unlock();
        }
    }

    /**
     * Current state of one waiting request.
     *
     * @param ahead            turns queued before this one; {@code 0} means next
     * @param queueSize        total turns waiting (including this one)
     * @param estimatedWaitMs  rough wait estimate derived from the recent mean
     *                         turn duration
     */
    public record QueueStatus(int ahead, int queueSize, long estimatedWaitMs) {
    }

    private record Ticket(long seq) {
    }

    public static final class Permit implements AutoCloseable {

        private final Runnable release;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Permit(Runnable release) {
            this.release = release;
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            release.run();
        }
    }
}