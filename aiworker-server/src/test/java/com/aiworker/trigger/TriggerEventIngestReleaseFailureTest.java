package com.aiworker.trigger;

import com.aiworker.trigger.dispatch.TriggerDispatcher;
import com.aiworker.trigger.ingest.BotSelfFilter;
import com.aiworker.trigger.ingest.TriggerDispatchDedupService;
import com.aiworker.trigger.ingest.TriggerEventEnvelope;
import com.aiworker.trigger.ingest.TriggerEventIngestService;
import com.aiworker.trigger.ingest.TriggerPatternMatcher;
import com.aiworker.trigger.model.TriggerEntity;
import com.aiworker.trigger.model.TriggerEventEntity;
import com.aiworker.trigger.repository.TriggerEventMapper;
import com.aiworker.trigger.repository.TriggerMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TriggerEventIngestReleaseFailureTest {

    @Test
    void auditFailureDoesNotLetReleaseErrorsEscapeOrDropTheFailedResult() {
        Fixture fixture = new Fixture();
        when(fixture.eventMapper.insert(any(TriggerEventEntity.class))).thenThrow(new RuntimeException("audit table down"));

        List<TriggerEventIngestService.IngestResult> results = fixture.service.ingest(fixture.envelope());

        assertEquals(TriggerEventIngestService.Reason.DISPATCH_ERROR,
                results.get(0).droppedReason());
        verify(fixture.dedup).release(anyString(), eq(99L));
    }

    @Test
    void rejectedAsyncSubmissionDoesNotLetReleaseErrorsEscape() throws InterruptedException {
        ThreadPoolExecutor rejected = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>());
        rejected.shutdown();
        assertTrue(rejected.awaitTermination(5, TimeUnit.SECONDS));
        Fixture fixture = new Fixture(rejected);

        List<TriggerEventIngestService.IngestResult> results = fixture.service.ingest(fixture.envelope());

        assertEquals(TriggerEventIngestService.Reason.DISPATCH_ERROR,
                results.get(0).droppedReason());
        verify(fixture.dedup).release(anyString(), eq(99L));
    }

    private static final class Fixture {
        final TriggerMapper triggerMapper = mock(TriggerMapper.class);
        final TriggerEventMapper eventMapper = mock(TriggerEventMapper.class);
        final TriggerDispatchDedupService dedup = mock(TriggerDispatchDedupService.class);
        final TriggerDispatcher dispatcher = mock(TriggerDispatcher.class);
        final BotSelfFilter botSelfFilter = mock(BotSelfFilter.class);
        final TriggerPatternMatcher patternMatcher = mock(TriggerPatternMatcher.class);
        final TriggerEventIngestService service;

        Fixture() {
            this(null);
        }

        Fixture(ThreadPoolExecutor rejectedExecutor) {
            TriggerEntity trigger = new TriggerEntity();
            trigger.setId(7L);
            trigger.setWorkspaceId(99L);
            trigger.setPatternType("webhook");
            trigger.setEnabled(true);
            trigger.setDeleted(0);
            trigger.setRateLimitPerMin(0);
            trigger.setDedupWindowSecs(60);
            when(triggerMapper.selectList(any())).thenReturn(List.of(trigger));
            when(patternMatcher.matches(any(), any())).thenReturn(true);
            when(dedup.claim(anyString(), anyLong(), anyLong()))
                    .thenReturn(TriggerDispatchDedupService.DispatchClaim.NEW);
            doThrow(new RuntimeException("dedup store down"))
                    .when(dedup).release(anyString(), anyLong());
            when(eventMapper.insert(any(TriggerEventEntity.class))).thenReturn(1);
            service = new TriggerEventIngestService(triggerMapper, eventMapper, dedup,
                    dispatcher, botSelfFilter, new ObjectMapper(), patternMatcher);
            if (rejectedExecutor != null) {
                ReflectionTestUtils.setField(service, "asyncDispatch", true);
                ReflectionTestUtils.setField(service, "dispatchExecutor", rejectedExecutor);
            }
        }

        TriggerEventEnvelope envelope() {
            return new TriggerEventEnvelope(99L, "webhook", "evt-release", "u", Map.of("k", "v"));
        }
    }
}
