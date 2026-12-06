package com.aiworker.trigger;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;
import com.aiworker.trigger.dispatch.WorkflowGraphLoader;
import com.aiworker.trigger.ingest.BotSelfFilter;
import com.aiworker.trigger.ingest.TriggerEventEnvelope;
import com.aiworker.trigger.ingest.TriggerEventIngestService;
import com.aiworker.trigger.model.TriggerEntity;
import com.aiworker.trigger.repository.TriggerMapper;
import com.aiworker.trigger.service.TriggerService;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.StubAgentInvoker;
import com.aiworker.workflow.runtime.StubAgentInvokerConfig;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the four-stage ingest pipeline end-to-end against H2 with stub
 * agent invocation and stub workflow graph loading: the dedup window
 * collapses repeated events, the per-trigger sliding rate limit drops
 * over-cap events, the bot-self filter shields against echo loops, and
 * a clean event produces exactly one workflow run.
 */
@SpringBootTest(
        classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:trigger_ingest_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import({StubAgentInvokerConfig.class,
        TriggerDispatcherWorkflowTest.StubGraphLoaderConfig.class,
        TriggerEventIngestServiceTest.SwitchableBotFilterConfig.class})
class TriggerEventIngestServiceTest {

    @Autowired private TriggerService triggerService;
    @Autowired private TriggerMapper triggerMapper;
    @Autowired private TriggerEventIngestService ingest;
    @Autowired private WorkflowRunMapper runMapper;
    @Autowired private TriggerDispatcherWorkflowTest.StubGraphLoader stubGraphLoader;
    @Autowired private StubAgentInvoker stubInvoker;
    @Autowired private SwitchableBotFilter botFilter;

    // Each test uses its own (workspaceId, patternType=webhook) pair so the
    // ingest's selectList only returns the trigger this test owns. webhook
    // is the pass-through pattern documented in TriggerPatternMatcher; we
    // can't reuse synthetic types like "evt.clean" anymore because the
    // matcher correctly fails closed on unknown pattern types now.

    @Test
    @DisplayName("A clean event for one matching trigger produces one workflow run.")
    void cleanEventFiresOnce() {
        long ws = 91000L;
        TriggerEntity t = createTrigger(ws, "hook", 9100L, "webhook", 60, 60);
        bindGraph(9100L);
        stubInvoker.respond("greeter", "ok");

        List<TriggerEventIngestService.IngestResult> results = ingest.ingest(envelope(
                ws, "clean-evt-1", "u-1", "webhook"));
        assertEquals(1, results.size());
        assertTrue(results.get(0).fired());
        assertEquals(t.getId(), results.get(0).triggerId());

        List<WorkflowRunEntity> runs = runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9100L));
        assertEquals(1, runs.size());
    }

    @Test
    @DisplayName("Dedup window collapses repeated events with the same eventId.")
    void duplicateEventIdIsDropped() {
        long ws = 92000L;
        createTrigger(ws, "dedup", 9200L, "webhook", 60, 60);
        bindGraph(9200L);
        stubInvoker.respond("greeter", "ok");

        var first = ingest.ingest(envelope(ws, "evt-dup", "u", "webhook"));
        var second = ingest.ingest(envelope(ws, "evt-dup", "u", "webhook"));

        assertTrue(first.get(0).fired());
        assertFalse(second.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.DUPLICATE, second.get(0).droppedReason());

        List<WorkflowRunEntity> runs = runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9200L));
        assertEquals(1, runs.size());
    }

    @Test
    @DisplayName("Payload fallback dedup stays inside one workspace and trigger.")
    void payloadFallbackIsScopedToWorkspaceAndTrigger() {
        long ws1 = 92500L;
        long ws2 = 92600L;
        createTrigger(ws1, "fallback", 9250L, "webhook", 60, 60);
        createTrigger(ws1, "fallback-twin", 9251L, "webhook", 60, 60);
        createTrigger(ws2, "fallback", 9260L, "webhook", 60, 60);
        stubInvoker.reset();
        stubGraphLoader.reset();
        String graph = "{\"steps\":[{\"name\":\"a\",\"agentName\":\"greeter\","
                + "\"mode\":{\"type\":\"sequential\"},\"promptTemplate\":\"go\"}]}";
        stubGraphLoader.bind(9250L, 1L, graph);
        stubGraphLoader.bind(9251L, 1L, graph);
        stubGraphLoader.bind(9260L, 1L, graph);

        var first = ingest.ingest(envelope(ws1, null, "u", "webhook"));
        var duplicate = ingest.ingest(envelope(ws1, null, "u", "webhook"));
        var otherWorkspace = ingest.ingest(envelope(ws2, null, "u", "webhook"));

        assertEquals(2, first.size());
        assertTrue(first.stream().allMatch(TriggerEventIngestService.IngestResult::fired),
                "two triggers in the same workspace must both fire on one id-less payload");
        assertEquals(2, duplicate.size());
        assertTrue(duplicate.stream().allMatch(
                        r -> r.droppedReason() == TriggerEventIngestService.Reason.DUPLICATE),
                "each trigger dedups the repeated payload inside its own scope");
        assertTrue(otherWorkspace.get(0).fired(),
                "an id-less payload in another workspace must not be blocked");
    }

    @Test
    @DisplayName("A skipped dispatch releases its claim so the same event can retry.")
    void skippedDispatchReleasesClaimAndAllowsRetry() {
        long ws = 96000L;
        createTrigger(ws, "retry", 9600L, "webhook", 60, 60);
        stubGraphLoader.reset();
        stubGraphLoader.bindMissing(9600L);

        var first = ingest.ingest(envelope(ws, "evt-retry", "u", "webhook"));
        assertFalse(first.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.DISPATCH_SKIPPED, first.get(0).droppedReason());

        bindGraph(9600L);
        var second = ingest.ingest(envelope(ws, "evt-retry", "u", "webhook"));
        assertTrue(second.get(0).fired());
        List<WorkflowRunEntity> runs = runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9600L));
        assertEquals(1, runs.size());
    }

    @Test
    @DisplayName("A failed dispatch releases its claim so the same event can retry.")
    void failedDispatchReleasesClaimAndAllowsRetry() {
        long ws = 98000L;
        TriggerEntity trigger = createTrigger(ws, "render-retry", 9800L, "webhook", 60, 60);
        bindGraph(9800L);
        stubInvoker.respond("greeter", "ok");
        trigger.setPayloadTemplate("not-json");
        triggerMapper.updateById(trigger);

        var first = ingest.ingest(envelope(ws, "evt-failed-retry", "u", "webhook"));
        assertFalse(first.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.DISPATCH_ERROR,
                first.get(0).droppedReason());

        trigger.setPayloadTemplate(null);
        triggerMapper.updateById(trigger);
        var second = ingest.ingest(envelope(ws, "evt-failed-retry", "u", "webhook"));
        assertTrue(second.get(0).fired());
        assertEquals(1, runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9800L)).size());
    }

    @Test
    @DisplayName("A global eventId cannot be reused by another workspace or trigger.")
    void eventIdCannotBeReusedAcrossWorkspaceOrTrigger() {
        long firstWs = 97000L;
        long secondWs = 97001L;
        createTrigger(firstWs, "owner", 9700L, "webhook", 60, 60);
        createTrigger(secondWs, "other", 9701L, "webhook", 60, 60);
        bindGraph(9700L);
        stubInvoker.respond("greeter", "ok");

        var first = ingest.ingest(envelope(firstWs, "global-evt-1", "u", "webhook"));
        var reused = ingest.ingest(envelope(secondWs, "global-evt-1", "u", "webhook"));

        assertTrue(first.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.DISPATCH_ERROR,
                reused.get(0).droppedReason());
        List<TriggerEntity> secondTriggers = triggerMapper.selectList(
                new LambdaQueryWrapper<TriggerEntity>()
                        .eq(TriggerEntity::getWorkspaceId, secondWs));
        assertEquals(1, secondTriggers.size());
        String error = secondTriggers.get(0).getLastError();
        assertTrue(error.contains("eventId=global-evt-1"));
        assertTrue(error.contains("requestedWorkspaceId=97001"));
        assertTrue(error.contains("existingWorkspaceId=97000"));
        assertTrue(runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9701L)).isEmpty());
    }

    @Test
    @DisplayName("Long event IDs that share a prefix are not aliased.")
    void longEventIdsSharingPrefixRemainDistinct() {
        long ws = 99000L;
        createTrigger(ws, "long-id", 9900L, "webhook", 60, 60);
        bindGraph(9900L);
        stubInvoker.respond("greeter", "ok");
        String prefix = "x".repeat(120);

        var first = ingest.ingest(envelope(ws, prefix + "A", "u", "webhook"));
        var second = ingest.ingest(envelope(ws, prefix + "B", "u", "webhook"));

        assertTrue(first.get(0).fired());
        assertTrue(second.get(0).fired());
        assertEquals(2, runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9900L)).size());
    }

    @Test
    @DisplayName("Sliding rate limit drops events past the per-minute cap.")
    void rateLimitedEventsAreDropped() {
        long ws = 93000L;
        createTrigger(ws, "burst", 9300L, "webhook", /* rate */ 2, 60);
        bindGraph(9300L);
        stubInvoker.respond("greeter", "ok");

        var r1 = ingest.ingest(envelope(ws, "burst-evt-1", "u", "webhook"));
        var r2 = ingest.ingest(envelope(ws, "burst-evt-2", "u", "webhook"));
        var r3 = ingest.ingest(envelope(ws, "burst-evt-3", "u", "webhook"));

        assertTrue(r1.get(0).fired());
        assertTrue(r2.get(0).fired());
        assertFalse(r3.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.RATE_LIMITED, r3.get(0).droppedReason());
    }

    @Test
    @DisplayName("Bot-self events are dropped before any DB or dispatch work happens.")
    void botSelfFilterDropsEcho() {
        long ws = 94000L;
        createTrigger(ws, "echo", 9400L, "webhook", 60, 60);
        bindGraph(9400L);
        botFilter.flagAsBot("bot-account");

        var results = ingest.ingest(envelope(ws, "echo-evt-1", "bot-account", "webhook"));
        assertEquals(1, results.size());
        assertFalse(results.get(0).fired());
        assertEquals(TriggerEventIngestService.Reason.BOT_SELF, results.get(0).droppedReason());

        List<WorkflowRunEntity> runs = runMapper.selectList(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getWorkflowId, 9400L));
        assertTrue(runs.isEmpty(), "no run row for bot-self event");
    }

    @Test
    @DisplayName("Triggers exhausted on max_fires drop further events without dispatch.")
    void exhaustedTriggerStopsFiring() {
        long ws = 95000L;
        TriggerEntity t = createTrigger(ws, "oneshot", 9500L, "webhook", 60, 60);
        bindGraph(9500L);
        TriggerEntity row = triggerMapper.selectById(t.getId());
        row.setMaxFires(1L);
        row.setFireCount(1L);
        triggerMapper.updateById(row);

        var results = ingest.ingest(envelope(ws, "evt-late", "u", "webhook"));
        assertEquals(TriggerEventIngestService.Reason.EXHAUSTED, results.get(0).droppedReason());
    }

    private TriggerEntity createTrigger(long workspaceId, String name, long workflowId,
                                        String patternType, int ratePerMin, int dedupWindowSecs) {
        TriggerEntity t = new TriggerEntity();
        t.setWorkspaceId(workspaceId);
        t.setName(name);
        t.setPatternType(patternType);
        t.setPatternJson("{}");
        t.setTargetType("workflow");
        t.setTargetId(workflowId);
        t.setEnabled(true);
        t.setRateLimitPerMin(ratePerMin);
        t.setDedupWindowSecs(dedupWindowSecs);
        t.setBotSelfFilter(true);
        return triggerService.create(t);
    }

    private void bindGraph(long workflowId) {
        stubInvoker.reset();
        stubGraphLoader.reset();
        stubGraphLoader.bind(workflowId, 1L,
                "{\"steps\":[{\"name\":\"a\",\"agentName\":\"greeter\","
                        + "\"mode\":{\"type\":\"sequential\"},\"promptTemplate\":\"go\"}]}");
    }

    private static TriggerEventEnvelope envelope(long workspaceId, String eventId,
                                                 String senderId, String patternType) {
        return new TriggerEventEnvelope(workspaceId, patternType, eventId, senderId,
                Map.of("hello", "world"));
    }

    @TestConfiguration
    static class SwitchableBotFilterConfig {
        @Bean
        @Primary
        SwitchableBotFilter switchableBotFilter() { return new SwitchableBotFilter(); }
    }

    static class SwitchableBotFilter implements BotSelfFilter {
        private final Set<String> bots = new CopyOnWriteArraySet<>();

        void flagAsBot(String senderId) { bots.add(senderId); }

        @Override
        public boolean isBotSelf(long workspaceId, String senderId) {
            return bots.contains(senderId);
        }
    }
}
