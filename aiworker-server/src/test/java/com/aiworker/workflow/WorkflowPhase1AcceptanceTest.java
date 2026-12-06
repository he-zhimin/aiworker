package com.aiworker.workflow;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.aiworker.workflow.runtime.DagRecoveryService;
import com.aiworker.workflow.runtime.DagWorkflowStore;
import com.aiworker.workflow.runtime.PayloadStore;
import com.aiworker.workflow.runtime.StubAgentInvoker;
import com.aiworker.workflow.runtime.StubAgentInvokerConfig;
import com.aiworker.workflow.runtime.WorkflowEvent;
import com.aiworker.workflow.runtime.WorkflowEventService;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.aiworker.workflow.runtime.WorkflowResumer;
import com.aiworker.workflow.runtime.WorkflowRunner;
import com.aiworker.workflow.runtime.WorkflowRunRequest;
import com.aiworker.workflow.runtime.WorkflowRunResult;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:phase1_acceptance_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        // The lease heartbeat ticks every lease/3 (10s at the 30s default) and
        // interrupts the executing thread when a renew throws. Under
        // full-suite load that can abort a healthy run, so keep the heartbeat
        // from firing while this test runs.
        "aiworker.workflow.dag-runtime.lease-seconds=300",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import(StubAgentInvokerConfig.class)
class WorkflowPhase1AcceptanceTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowResumer resumer;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;
    @Autowired WorkflowDagAttemptMapper attempts;
    @Autowired WorkflowRevisionMapper revisions;
    @Autowired WorkflowEventService events;
    @Autowired DagRecoveryService recovery;
    @Autowired DagWorkflowStore store;
    @Autowired PayloadStore payloadStore;
    @Autowired StubAgentInvoker invoker;

    @Test
    void phaseOneAcceptsParallelJoinSnapshotResumeAndBoundedRework() {
        invoker.reset();
        invoker.respond("root", "root");
        invoker.respond("left", "left");
        invoker.respond("right", "right");
        invoker.respond("join", "joined");
        invoker.respond("tail", "done");
        WorkflowGraph graph = acceptanceGraph();

        WorkflowRunResult initial = router.run(graph,
                new WorkflowRunRequest(101L, 1L, 199L, "acceptance", Map.of()));
        assertEquals("paused", initial.state());
        assertEquals(1, invoker.invocationCount("root"));
        assertEquals(1, invoker.invocationCount("left"));
        assertEquals(1, invoker.invocationCount("right"));
        assertEquals(1, invoker.invocationCount("join"));
        assertTrue(invoker.lastPromptFor("join").contains("right"),
                "join must observe the later original step index output");
        assertEquals(0, invoker.invocationCount("tail"));

        WorkflowGraph latestRevision = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"wrong","mode":{"type":"agent"},"agentName":"wrong"}],"edges":[]}
                """);
        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setId(2L);
        revision.setWorkflowId(101L);
        revision.setRevision(2);
        revision.setGraphJson("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"wrong","mode":{"type":"agent"},"agentName":"wrong"}],"edges":[]}
                """);
        revision.setSchemaVersion("2.0");
        revision.setPublishedNote("acceptance latest revision");
        revision.setPublishedBy(1L);
        revisions.insert(revision);
        invoker.respond("wrong", "wrong");

        WorkflowRunPauseEntity pause = openPause(initial.runId(), "approve", 0);
        WorkflowResumer.Outcome approved = resumer.resume(latestRevision, pause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", approved.finalResult().state());
        assertEquals(1L, runs.selectById(initial.runId()).getRevisionId());
        assertEquals(1, invoker.invocationCount("tail"));
        assertEquals(0, invoker.invocationCount("wrong"));
        assertEquals(WorkflowResumer.Outcome.Kind.ALREADY_RESOLVED,
                resumer.resume(latestRevision, pause.getPauseToken(),
                        WorkflowResumer.ResumeOutcome.APPROVED, null).kind());
        assertEquals(1, invoker.invocationCount("tail"));
        assertContinuousEventsAndAttempts(initial.runId());

        int tailBeforeRework = invoker.invocationCount("tail");
        WorkflowRunResult rework = router.run(graph,
                new WorkflowRunRequest(102L, 1L, 199L, "acceptance", Map.of()));
        int leftBeforeRework = invoker.invocationCount("left");
        int rightBeforeRework = invoker.invocationCount("right");
        int joinBeforeRework = invoker.invocationCount("join");
        int rootBeforeRework = invoker.invocationCount("root");
        resumer.resume(graph, openPause(rework.runId(), "approve", 0).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);
        assertEquals("paused", runs.selectById(rework.runId()).getState());
        assertEquals(leftBeforeRework + 1, invoker.invocationCount("left"));
        assertEquals(rightBeforeRework, invoker.invocationCount("right"));
        assertEquals(joinBeforeRework + 1, invoker.invocationCount("join"));
        assertEquals(rootBeforeRework, invoker.invocationCount("root"));
        assertEquals(1, step(rework.runId(), "left", 1).getReworkNo());

        WorkflowResumer.Outcome exhausted = resumer.resume(graph,
                openPause(rework.runId(), "approve", 1).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);
        assertEquals(WorkflowResumer.Outcome.Kind.FAILED, exhausted.kind());
        assertEquals("failed", runs.selectById(rework.runId()).getState());
        assertTrue(runs.selectById(rework.runId()).getErrorMessage().contains("reworks_exhausted"));
        assertEquals(leftBeforeRework + 1, invoker.invocationCount("left"));
        assertEquals(rightBeforeRework, invoker.invocationCount("right"));
        assertEquals(tailBeforeRework, invoker.invocationCount("tail"));
        assertContinuousEventsAndAttempts(rework.runId());
    }

    @Test
    void recoveryFinishesCommittedResumeWithoutReplayingCompletedNodesAndFencesOldWriter() {
        invoker.reset();
        invoker.respond("root", "root");
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"root","mode":{"type":"agent"},"agentName":"root"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"root","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph,
                new WorkflowRunRequest(103L, 1L, 199L, "acceptance", Map.of()));
        WorkflowRunPauseEntity pause = openPause(initial.runId(), "approve", 0);
        WorkflowRunStepEntity approval = steps.selectById(pause.getStepId());
        String outputRef = payloadStore.storeJson(199L, Map.of("outcome", "approved"));
        approval.setState("succeeded");
        approval.setOutputRef(outputRef);
        approval.setOutputContentType("json");
        approval.setRoutesJson("{\"routes\":{\"approve\":[\"tail\"]},\"targets\":{\"tail\":true}}");
        steps.updateById(approval);
        WorkflowDagAttemptEntity attempt = attempts.selectOne(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, initial.runId())
                .eq(WorkflowDagAttemptEntity::getNodeName, "approve"));
        attempt.setState("completed");
        attempt.setOutputRef(outputRef);
        attempts.updateById(attempt);
        pause.setResumedAt(java.time.LocalDateTime.now());
        pause.setResumeOutcome("approved");
        pauses.updateById(pause);

        WorkflowRunEntity crashed = runs.selectById(initial.runId());
        long oldGeneration = crashed.getLeaseGeneration();
        crashed.setState("running");
        crashed.setLeaseOwner("crashed-resume");
        crashed.setLeaseExpiresAt(Instant.now().minusSeconds(60));
        runs.updateById(crashed);
        WorkflowLease oldLease = new WorkflowLease(initial.runId(), 199L, "crashed-resume",
                oldGeneration, Instant.now().minusSeconds(60));

        assertEquals(1, recovery.recoverExpiredRuns());
        WorkflowRunEntity recovered = runs.selectById(initial.runId());
        assertEquals("succeeded", recovered.getState());
        assertTrue(recovered.getLeaseGeneration() > oldGeneration);
        assertEquals(1, invoker.invocationCount("root"));
        assertEquals(1, invoker.invocationCount("tail"));
        assertThrows(com.aiworker.workflow.runtime.LeaseLostException.class,
                () -> store.finish(oldLease, "failed", null, "stale"));
        assertContinuousEventsAndAttempts(initial.runId());
    }

    private static WorkflowGraph acceptanceGraph() {
        return new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper()).parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"root","mode":{"type":"agent"},"agentName":"root"},
                  {"name":"left","mode":{"type":"agent"},"agentName":"left","outputVar":"shared","maxAttempts":2},
                  {"name":"right","mode":{"type":"agent"},"agentName":"right","outputVar":"shared","maxAttempts":2},
                  {"name":"join","mode":{"type":"agent"},"agentName":"join","promptTemplate":"joined={{ outputs.shared }}","maxAttempts":2},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"left","maxReworks":1,"reworkPolicy":"targeted_fix"},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"root","to":"left","kind":"success"},
                          {"from":"root","to":"right","kind":"success"},
                          {"from":"left","to":"join","kind":"success"},
                          {"from":"right","to":"join","kind":"success"},
                          {"from":"join","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
    }

    private void assertContinuousEventsAndAttempts(long runId) {
        List<WorkflowEvent> runEvents = events.list(runId, 199L);
        assertFalse(runEvents.isEmpty());
        for (int i = 0; i < runEvents.size(); i++) {
            assertEquals(i + 1L, runEvents.get(i).eventSeq());
        }
        long attemptCount = attempts.selectCount(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, runId));
        long startedEvents = runEvents.stream()
                .filter(event -> "node_started".equals(event.eventType())).count();
        assertEquals(attemptCount, startedEvents);
        assertEquals(1, runEvents.stream()
                .filter(event -> "run_completed".equals(event.eventType())).count());
    }

    private WorkflowRunPauseEntity openPause(long runId, String stepName, int reworkNo) {
        WorkflowRunStepEntity row = step(runId, stepName, reworkNo);
        assertNotNull(row);
        WorkflowRunPauseEntity pause = pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .eq(WorkflowRunPauseEntity::getStepId, row.getId())
                .isNull(WorkflowRunPauseEntity::getResumedAt));
        assertNotNull(pause);
        return pause;
    }

    private WorkflowRunStepEntity step(long runId, String name, int reworkNo) {
        return steps.selectOne(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, runId)
                .eq(WorkflowRunStepEntity::getStepName, name)
                .eq(WorkflowRunStepEntity::getReworkNo, reworkNo)
                .orderByDesc(WorkflowRunStepEntity::getAttemptNo).last("LIMIT 1"));
    }
}
