package com.aiworker.trigger;

import com.aiworker.trigger.dispatch.DispatchResult;
import com.aiworker.trigger.dispatch.TriggerDispatcher;
import com.aiworker.trigger.ingest.BotSelfFilter;
import com.aiworker.trigger.ingest.TriggerDispatchDedupService;
import com.aiworker.trigger.ingest.TriggerEventEnvelope;
import com.aiworker.trigger.ingest.TriggerEventIngestService;
import com.aiworker.trigger.ingest.TriggerPatternMatcher;
import com.aiworker.trigger.model.TriggerEntity;
import com.aiworker.trigger.repository.TriggerEventMapper;
import com.aiworker.trigger.repository.TriggerMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TriggerEventIngestAsyncTest {

    @Test
    void callerRunsTaskFailureDoesNotReleaseSuccessfulClaim() throws Exception {
        TriggerMapper triggers = mock(TriggerMapper.class);
        TriggerEventMapper audit = mock(TriggerEventMapper.class);
        TriggerDispatchDedupService dedup = mock(TriggerDispatchDedupService.class);
        TriggerDispatcher dispatcher = mock(TriggerDispatcher.class);
        BotSelfFilter bots = mock(BotSelfFilter.class);
        TriggerPatternMatcher matcher = mock(TriggerPatternMatcher.class);
        TriggerEntity trigger = new TriggerEntity();
        trigger.setId(7L);
        trigger.setWorkspaceId(99L);
        trigger.setPatternType("webhook");
        trigger.setTargetType("workflow");
        trigger.setTargetId(70L);
        trigger.setEnabled(true);
        trigger.setRateLimitPerMin(60);
        trigger.setBotSelfFilter(false);
        when(triggers.selectList(any())).thenReturn(List.of(trigger));
        when(matcher.matches(any(), any())).thenReturn(true);
        when(dedup.claim(anyString(), anyLong(), anyLong()))
                .thenReturn(TriggerDispatchDedupService.DispatchClaim.NEW);
        when(dispatcher.dispatch(any(), any())).thenReturn(DispatchResult.fired(700L));
        doThrow(new IllegalStateException("transient complete failure"))
                .when(dedup).complete(anyString(), anyLong());

        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>(1), runnable -> {
                    Thread thread = new Thread(runnable, "trigger-async-test");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.CallerRunsPolicy());
        CountDownLatch occupied = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean blockerStarted = new AtomicBoolean();
        executor.execute(() -> {
            blockerStarted.set(true);
            occupied.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(occupied.await(5, TimeUnit.SECONDS));
        executor.execute(() -> { });
        TriggerEventIngestService ingest = new TriggerEventIngestService(
                triggers, audit, dedup, dispatcher, bots, new ObjectMapper(), matcher);
        ReflectionTestUtils.setField(ingest, "asyncDispatch", true);
        ReflectionTestUtils.setField(ingest, "dispatchExecutor", executor);
        try {
            List<TriggerEventIngestService.IngestResult> results = ingest.ingest(
                    new TriggerEventEnvelope(99L, "webhook", "async-evt-1", "user", Map.of()));
            assertTrue(results.get(0).fired());
            verify(dedup, never()).release(anyString(), anyLong());
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void shutDownExecutorRejectsIngestInsteadOfSilentlyDroppingTheTask() throws Exception {
        TriggerMapper triggers = mock(TriggerMapper.class);
        TriggerEventMapper audit = mock(TriggerEventMapper.class);
        TriggerDispatchDedupService dedup = mock(TriggerDispatchDedupService.class);
        TriggerDispatcher dispatcher = mock(TriggerDispatcher.class);
        BotSelfFilter bots = mock(BotSelfFilter.class);
        TriggerPatternMatcher matcher = mock(TriggerPatternMatcher.class);
        TriggerEntity trigger = new TriggerEntity();
        trigger.setId(7L);
        trigger.setWorkspaceId(99L);
        trigger.setPatternType("webhook");
        trigger.setTargetType("workflow");
        trigger.setTargetId(70L);
        trigger.setEnabled(true);
        trigger.setRateLimitPerMin(60);
        trigger.setBotSelfFilter(false);
        when(triggers.selectList(any())).thenReturn(List.of(trigger));
        when(matcher.matches(any(), any())).thenReturn(true);
        when(dedup.claim(anyString(), anyLong(), anyLong()))
                .thenReturn(TriggerDispatchDedupService.DispatchClaim.NEW);
        when(dispatcher.dispatch(any(), any())).thenReturn(DispatchResult.fired(700L));

        TriggerEventIngestService ingest = new TriggerEventIngestService(
                triggers, audit, dedup, dispatcher, bots, new ObjectMapper(), matcher);
        ReflectionTestUtils.setField(ingest, "asyncDispatch", true);
        ReflectionTestUtils.setField(ingest, "dispatchPoolSize", 1);
        ReflectionTestUtils.setField(ingest, "dispatchQueueCapacity", 1);

        assertTrue(ingest.ingest(new TriggerEventEnvelope(
                99L, "webhook", "async-evt-before-shutdown", "user", Map.of())).get(0).fired());
        ThreadPoolExecutor executor = (ThreadPoolExecutor)
                ReflectionTestUtils.getField(ingest, "dispatchExecutor");
        assertNotNull(executor);
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));

        List<TriggerEventIngestService.IngestResult> results = ingest.ingest(
                new TriggerEventEnvelope(99L, "webhook", "async-evt-after-shutdown", "user", Map.of()));

        assertFalse(results.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.DISPATCH_ERROR,
                results.get(0).droppedReason());
        verify(dedup).release(eq("async-evt-after-shutdown"), eq(99L));
        verify(dispatcher, times(1)).dispatch(any(), any());
    }
}
