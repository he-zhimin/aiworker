package com.aiworker.llm.failover;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-provider bulkhead in front of every LLM streaming call.
 *
 * <p>Purpose: keep one slow or rate-limited provider from consuming every
 * worker on the node, and stop bursts from turning into provider-side 429s.
 * {@link NodeStreamingChatHelper} acquires a permit before each attempt and
 * releases it when the attempt ends; when no permit is available within
 * {@code queue-wait-ms} the caller hands the turn to the fallback chain
 * instead of waiting indefinitely.</p>
 *
 * <p>Three independent limits per provider:
 * <ul>
 *   <li><b>Concurrency</b> — concurrent streaming calls ({@code max-concurrent-per-provider}).</li>
 *   <li><b>RPM</b> — request budget per fixed minute ({@code requests-per-minute}, 0 = off).</li>
 *   <li><b>TPM</b> — token budget per fixed minute ({@code tokens-per-minute}, 0 = off).
 *       Cost is the caller's prompt-size estimate; it is deliberately coarse —
 *       this is a burst fence, not a billing meter.</li>
 * </ul>
 *
 * <p>Providers with an unknown id bypass the bulkhead (fail-open, legacy
 * callers and tests).</p>
 */
@Component
public class ProviderBulkhead {

    private static final long MINUTE_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final int maxConcurrent;
    private final long queueWaitMs;
    private final int requestsPerMinute;
    private final int tokensPerMinute;
    private final MeterRegistry meterRegistry;
    private final Cache<String, ProviderState> states;
    private final Counter rejectedConcurrency;
    private final Counter rejectedRpm;
    private final Counter rejectedTpm;

    public ProviderBulkhead(
            @Value("${aiworker.llm.bulkhead.max-concurrent-per-provider:8}") int maxConcurrent,
            @Value("${aiworker.llm.bulkhead.queue-wait-ms:500}") long queueWaitMs,
            @Value("${aiworker.llm.bulkhead.requests-per-minute:0}") int requestsPerMinute,
            @Value("${aiworker.llm.bulkhead.tokens-per-minute:0}") int tokensPerMinute,
            MeterRegistry meterRegistry) {
        this.maxConcurrent = Math.max(1, maxConcurrent);
        this.queueWaitMs = Math.max(0, queueWaitMs);
        this.requestsPerMinute = Math.max(0, requestsPerMinute);
        this.tokensPerMinute = Math.max(0, tokensPerMinute);
        this.meterRegistry = meterRegistry;
        this.states = Caffeine.newBuilder()
                .maximumSize(64)
                .expireAfterAccess(Duration.ofHours(1))
                .build();
        this.rejectedConcurrency = Counter.builder("aiworker.llm.bulkhead.rejected")
                .tag("reason", "concurrency")
                .description("LLM calls that found every provider slot busy")
                .register(meterRegistry);
        this.rejectedRpm = Counter.builder("aiworker.llm.bulkhead.rejected")
                .tag("reason", "rpm")
                .description("LLM calls rejected by the per-provider request budget")
                .register(meterRegistry);
        this.rejectedTpm = Counter.builder("aiworker.llm.bulkhead.rejected")
                .tag("reason", "tpm")
                .description("LLM calls rejected by the per-provider token budget")
                .register(meterRegistry);
    }

    /**
     * Reserve one streaming slot on {@code providerId}, waiting up to
     * {@code queue-wait-ms}.
     *
     * @param tokenCost coarse prompt-size estimate in tokens; ignored when TPM
     *                  tracking is disabled
     * @return the permit to close when the attempt ends, or {@code null} when
     *         the provider is at capacity or over its minute budget
     */
    public Permit tryAcquire(String providerId, int tokenCost) {
        if (providerId == null || providerId.isBlank()) {
            return Permit.NOOP;
        }
        ProviderState state = stateFor(providerId);
        boolean admitted;
        try {
            admitted = queueWaitMs == 0
                    ? state.slots.tryAcquire()
                    : state.slots.tryAcquire(queueWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        if (!admitted) {
            rejectedConcurrency.increment();
            return null;
        }
        synchronized (state.budget) {
            int denial = state.budget.tryReserve(1, requestsPerMinute, tokenCost, tokensPerMinute);
            if (denial != 0) {
                state.slots.release();
                if (denial == 1) {
                    rejectedRpm.increment();
                } else {
                    rejectedTpm.increment();
                }
                return null;
            }
        }
        return new Permit(state.slots);
    }

    public int maxConcurrentPerProvider() {
        return maxConcurrent;
    }

    private ProviderState stateFor(String providerId) {
        return states.get(providerId, id -> {
            ProviderState created = new ProviderState(maxConcurrent);
            Gauge.builder("aiworker.llm.bulkhead.inflight", created.slots,
                            s -> (double) (maxConcurrent - s.availablePermits()))
                    .tag("provider", id)
                    .description("LLM streaming calls in flight per provider")
                    .register(meterRegistry);
            return created;
        });
    }

    private static final class ProviderState {

        private final Semaphore slots;
        private final MinuteBudget budget = new MinuteBudget();

        private ProviderState(int maxConcurrent) {
            this.slots = new Semaphore(maxConcurrent, true);
        }
    }

    /**
     * Fixed one-minute window shared by the RPM and TPM counters. Callers hold
     * the owning {@code ProviderState.budget} monitor across check-and-consume
     * so a rejected TPM reservation cannot leave the RPM counter inflated.
     */
    private static final class MinuteBudget {

        private long windowStart = System.nanoTime();
        private int requests;
        private long tokens;

        /**
         * Check and commit both budgets in one step so a TPM rejection never
         * leaves the RPM counter charged.
         *
         * @return {@code 0} when reserved, {@code 1} on RPM denial, {@code 2}
         *         on TPM denial
         */
        private int tryReserve(int requestCost, int requestLimit, long tokenCost, int tokenLimit) {
            rollWindow();
            if (requestLimit > 0 && requests + requestCost > requestLimit) {
                return 1;
            }
            if (tokenLimit > 0 && tokenCost > 0 && tokens + tokenCost > tokenLimit) {
                return 2;
            }
            requests += requestCost;
            tokens += tokenCost;
            return 0;
        }

        private void rollWindow() {
            long now = System.nanoTime();
            if (now - windowStart >= MINUTE_NANOS) {
                windowStart = now;
                requests = 0;
                tokens = 0;
            }
        }
    }

    public static final class Permit implements AutoCloseable {

        public static final Permit NOOP = new Permit(null);

        private final Semaphore slots;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Permit(Semaphore slots) {
            this.slots = slots;
        }

        @Override
        public void close() {
            if (slots == null || !closed.compareAndSet(false, true)) {
                return;
            }
            slots.release();
        }
    }
}