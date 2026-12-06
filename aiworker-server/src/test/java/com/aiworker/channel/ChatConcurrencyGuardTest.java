package com.aiworker.channel;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class ChatConcurrencyGuardTest {

    private static final long POLL_MS = 10;

    private static ChatConcurrencyGuard guard(int maxConcurrent, int maxPerOwner) {
        return new ChatConcurrencyGuard(maxConcurrent, maxPerOwner, 8, POLL_MS, new SimpleMeterRegistry());
    }

    @Test
    @DisplayName("global limit rejects the next turn and recovers after close")
    void globalLimitRejectsAndRecovers() {
        ChatConcurrencyGuard guard = guard(1, 4);

        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();
        assertThat(guard.tryAcquire("bob")).isNull();

        first.close();
        ChatConcurrencyGuard.Permit again = guard.tryAcquire("bob");
        assertThat(again).isNotNull();
        again.close();
    }

    @Test
    @DisplayName("per-owner limit is independent of the global limit")
    void perOwnerLimit() {
        ChatConcurrencyGuard guard = guard(10, 1);

        ChatConcurrencyGuard.Permit alice = guard.tryAcquire("alice");
        assertThat(alice).isNotNull();
        assertThat(guard.tryAcquire("alice")).isNull();
        assertThat(guard.tryAcquire("bob")).isNotNull();

        alice.close();
        assertThat(guard.tryAcquire("alice")).isNotNull();
    }

    @Test
    @DisplayName("closing a permit twice does not release extra capacity")
    void closeIsIdempotent() {
        ChatConcurrencyGuard guard = guard(1, 1);

        ChatConcurrencyGuard.Permit permit = guard.tryAcquire("alice");
        assertThat(permit).isNotNull();
        permit.close();
        permit.close();

        ChatConcurrencyGuard.Permit reacquired = guard.tryAcquire("alice");
        assertThat(reacquired).isNotNull();
        assertThat(guard.tryAcquire("bob")).isNull();
    }

    @Test
    @DisplayName("blank owner collapses to a single anonymous bucket")
    void blankOwnerCollapses() {
        ChatConcurrencyGuard guard = guard(10, 1);

        assertThat(guard.tryAcquire(null)).isNotNull();
        assertThat(guard.tryAcquire("")).isNull();
        assertThat(guard.tryAcquire("   ")).isNull();
    }

    @Test
    @DisplayName("rejections are counted with a reason tag")
    void rejectionsAreCounted() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatConcurrencyGuard guard = new ChatConcurrencyGuard(1, 1, 8, POLL_MS, registry);

        guard.tryAcquire("alice");
        guard.tryAcquire("bob");

        assertThat(registry.get("aiworker.chat.rejected").tag("reason", "global").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("bounded wait is admitted as soon as a slot frees up")
    void queueAdmitsAfterRelease() throws Exception {
        ChatConcurrencyGuard guard = guard(1, 4);
        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<ChatConcurrencyGuard.Permit> waiting = CompletableFuture.supplyAsync(() -> {
                try {
                    return guard.acquire("bob", Duration.ofSeconds(5), () -> false, status -> { });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }, pool);

            Thread.sleep(100);
            assertThat(waiting).isNotDone();

            first.close();
            ChatConcurrencyGuard.Permit admitted = waiting.get(2, TimeUnit.SECONDS);
            assertThat(admitted).isNotNull();
            admitted.close();
            ChatConcurrencyGuard.Permit again = guard.tryAcquire("bob");
            assertThat(again).isNotNull();
            again.close();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("waiters are told how many turns are still ahead")
    void queueReportsPosition() throws Exception {
        ChatConcurrencyGuard guard = guard(1, 4);
        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            BlockingQueue<ChatConcurrencyGuard.QueueStatus> bobStatus = new LinkedBlockingQueue<>();
            CompletableFuture<ChatConcurrencyGuard.Permit> bob = queueFor(guard, pool, "bob", bobStatus);
            ChatConcurrencyGuard.QueueStatus bobView = bobStatus.poll(1, TimeUnit.SECONDS);
            assertThat(bobView).isNotNull();
            assertThat(bobView.ahead()).isEqualTo(0);

            BlockingQueue<ChatConcurrencyGuard.QueueStatus> carolStatus = new LinkedBlockingQueue<>();
            CompletableFuture<ChatConcurrencyGuard.Permit> carol = queueFor(guard, pool, "carol", carolStatus);
            ChatConcurrencyGuard.QueueStatus carolView = carolStatus.poll(1, TimeUnit.SECONDS);
            assertThat(carolView).isNotNull();
            assertThat(carolView.ahead()).isEqualTo(1);
            assertThat(carolView.queueSize()).isEqualTo(2);

            first.close();
            ChatConcurrencyGuard.Permit bobPermit = bob.get(2, TimeUnit.SECONDS);
            assertThat(bobPermit).isNotNull();
            bobPermit.close();
            ChatConcurrencyGuard.Permit carolPermit = carol.get(2, TimeUnit.SECONDS);
            assertThat(carolPermit).isNotNull();
            carolPermit.close();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("queue wait times out with an explicit rejection")
    void queueTimesOut() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatConcurrencyGuard guard = new ChatConcurrencyGuard(1, 4, 8, POLL_MS, registry);
        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();

        ChatConcurrencyGuard.Permit waiting = guard.acquire("bob", Duration.ofMillis(80), () -> false, status -> { });
        assertThat(waiting).isNull();
        assertThat(registry.get("aiworker.chat.rejected").tag("reason", "queue_timeout").counter().count())
                .isEqualTo(1.0);

        first.close();
        ChatConcurrencyGuard.Permit recovered = guard.tryAcquire("bob");
        assertThat(recovered).isNotNull();
        recovered.close();
    }

    @Test
    @DisplayName("a disconnected client leaves the queue without consuming a slot")
    void queueCancellation() throws Exception {
        ChatConcurrencyGuard guard = guard(1, 4);
        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();

        AtomicBoolean abandoned = new AtomicBoolean(false);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<ChatConcurrencyGuard.Permit> waiting = CompletableFuture.supplyAsync(() -> {
                try {
                    return guard.acquire("bob", Duration.ofSeconds(5), abandoned::get, status -> { });
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }, pool);

            Thread.sleep(60);
            abandoned.set(true);
            assertThat(waiting.get(2, TimeUnit.SECONDS)).isNull();

            first.close();
            ChatConcurrencyGuard.Permit bob = guard.tryAcquire("bob");
            assertThat(bob).isNotNull();
            bob.close();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a full wait queue rejects immediately")
    void queueCapacityRejects() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatConcurrencyGuard guard = new ChatConcurrencyGuard(1, 4, 1, POLL_MS, registry);
        ChatConcurrencyGuard.Permit first = guard.tryAcquire("alice");
        assertThat(first).isNotNull();

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<ChatConcurrencyGuard.Permit> bob = queueFor(guard, pool, "bob", new LinkedBlockingQueue<>());
            Thread.sleep(60);
            ChatConcurrencyGuard.Permit carol;
            try {
                carol = guard.acquire("carol", Duration.ofSeconds(1), () -> false, status -> { });
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            assertThat(carol).isNull();
            assertThat(registry.get("aiworker.chat.rejected").tag("reason", "queue_full").counter().count())
                    .isEqualTo(1.0);
            bob.cancel(true);
        } finally {
            pool.shutdownNow();
            first.close();
        }
    }

    private static CompletableFuture<ChatConcurrencyGuard.Permit> queueFor(
            ChatConcurrencyGuard guard, ExecutorService pool, String owner,
            BlockingQueue<ChatConcurrencyGuard.QueueStatus> sink) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return guard.acquire(owner, Duration.ofSeconds(5), () -> false, sink::add);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }, pool);
    }
}