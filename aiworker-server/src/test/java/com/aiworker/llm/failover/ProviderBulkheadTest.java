package com.aiworker.llm.failover;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderBulkheadTest {

    @Test
    @DisplayName("concurrency limit rejects once every slot is taken")
    void concurrencyLimit() {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 0, 0, 0, new SimpleMeterRegistry());

        ProviderBulkhead.Permit first = bulkhead.tryAcquire("openai", 0);
        assertThat(first).isNotSameAs(ProviderBulkhead.Permit.NOOP);
        assertThat(bulkhead.tryAcquire("openai", 0)).isNull();

        first.close();
        ProviderBulkhead.Permit again = bulkhead.tryAcquire("openai", 0);
        assertThat(again).isNotNull();
        again.close();
    }

    @Test
    @DisplayName("providers get independent slot pools")
    void perProviderIsolation() {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 0, 0, 0, new SimpleMeterRegistry());

        ProviderBulkhead.Permit openai = bulkhead.tryAcquire("openai", 0);
        assertThat(openai).isNotNull();
        ProviderBulkhead.Permit dashscope = bulkhead.tryAcquire("dashscope", 0);
        assertThat(dashscope).isNotNull();
        openai.close();
        dashscope.close();
    }

    @Test
    @DisplayName("bounded wait admits as soon as a slot frees up")
    void waitAdmitsAfterRelease() throws Exception {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 2_000, 0, 0, new SimpleMeterRegistry());
        ProviderBulkhead.Permit first = bulkhead.tryAcquire("openai", 0);
        assertThat(first).isNotNull();

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<ProviderBulkhead.Permit> waiting = CompletableFuture.supplyAsync(
                    () -> bulkhead.tryAcquire("openai", 0), pool);
            Thread.sleep(80);
            assertThat(waiting).isNotDone();

            first.close();
            ProviderBulkhead.Permit admitted = waiting.get(2, TimeUnit.SECONDS);
            assertThat(admitted).isNotNull();
            admitted.close();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("wait budget exhaustion returns null instead of blocking forever")
    void waitTimesOut() {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 60, 0, 0, new SimpleMeterRegistry());
        ProviderBulkhead.Permit first = bulkhead.tryAcquire("openai", 0);
        assertThat(first).isNotNull();

        long start = System.nanoTime();
        ProviderBulkhead.Permit second = bulkhead.tryAcquire("openai", 0);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(second).isNull();
        assertThat(elapsedMs).isLessThan(1_000L);
        first.close();
    }

    @Test
    @DisplayName("request budget rejects over-budget calls within the minute")
    void rpmBudget() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProviderBulkhead bulkhead = new ProviderBulkhead(10, 0, 2, 0, registry);

        ProviderBulkhead.Permit first = bulkhead.tryAcquire("openai", 0);
        ProviderBulkhead.Permit second = bulkhead.tryAcquire("openai", 0);
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        assertThat(bulkhead.tryAcquire("openai", 0)).isNull();
        assertThat(registry.get("aiworker.llm.bulkhead.rejected").tag("reason", "rpm").counter().count())
                .isEqualTo(1.0);

        first.close();
        second.close();
    }

    @Test
    @DisplayName("token budget rejects calls whose prompt estimate does not fit")
    void tpmBudget() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProviderBulkhead bulkhead = new ProviderBulkhead(10, 0, 0, 100, registry);

        ProviderBulkhead.Permit first = bulkhead.tryAcquire("openai", 60);
        assertThat(first).isNotNull();
        assertThat(bulkhead.tryAcquire("openai", 60)).isNull();
        assertThat(registry.get("aiworker.llm.bulkhead.rejected").tag("reason", "tpm").counter().count())
                .isEqualTo(1.0);

        first.close();
        // RPM was not charged for the rejected call: a smaller request still fits.
        ProviderBulkhead.Permit second = bulkhead.tryAcquire("openai", 30);
        assertThat(second).isNotNull();
        second.close();
    }

    @Test
    @DisplayName("unknown provider id fails open")
    void unknownProviderFailsOpen() {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 0, 0, 0, new SimpleMeterRegistry());

        ProviderBulkhead.Permit noop = bulkhead.tryAcquire(null, 0);
        assertThat(noop).isSameAs(ProviderBulkhead.Permit.NOOP);
        noop.close();
        noop.close();
        assertThat(bulkhead.tryAcquire("  ", 0)).isSameAs(ProviderBulkhead.Permit.NOOP);
    }

    @Test
    @DisplayName("closing a permit twice releases only one slot")
    void closeIsIdempotent() {
        ProviderBulkhead bulkhead = new ProviderBulkhead(1, 0, 0, 0, new SimpleMeterRegistry());

        ProviderBulkhead.Permit permit = bulkhead.tryAcquire("openai", 0);
        assertThat(permit).isNotNull();
        permit.close();
        permit.close();

        ProviderBulkhead.Permit second = bulkhead.tryAcquire("openai", 0);
        assertThat(second).isNotNull();
        assertThat(bulkhead.tryAcquire("openai", 0)).isNull();
        second.close();
    }
}