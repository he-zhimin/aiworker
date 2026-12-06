package com.aiworker.workflow.runtime;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_resume_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import(StubAgentInvokerConfig.class)
class DagWorkflowResumeIntegrationTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowResumer resumer;
    @Autowired WorkflowEventService events;
    @Autowired DagRecoveryService recovery;
    @Autowired PayloadStore payloadStore;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;
    @Autowired WorkflowDagAttemptMapper attempts;
    @Autowired StubAgentInvoker invoker;
    @Autowired RunWorkspaceService runWorkspace;
    @Autowired RunCheckpointService checkpoints;

    @Test
    void resumeRestoresWorkspaceFromLatestCheckpointWhenMissing() throws Exception {
        invoker.reset();
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"prepare","mode":{"type":"agent"},"agentName":"prepare"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"prepare","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(64L, 1L, 99L, "test", Map.of()));
        assertEquals("paused", initial.state());
        WorkflowRunPauseEntity pause = openPause(initial.runId());

        RunCheckpointEntity checkpoint = checkpoints.latest(initial.runId(), 99L).orElseThrow();
        java.nio.file.Path workspace = runWorkspace.resolveExisting(99L, initial.runId());
        Files.writeString(workspace.resolve("persist.txt"), "keep");
        RunCheckpointEntity withFile = checkpoints.create(initial.runId(), 99L, "test");
        assertTrue(withFile.getId() > checkpoint.getId());
        runWorkspace.delete(99L, initial.runId());
        assertFalse(Files.exists(workspace));

        WorkflowResumer.Outcome resumed = resumer.resume(graph, pause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, resumed.kind());
        assertEquals("succeeded", resumed.finalResult().state());
        assertEquals("keep", Files.readString(runWorkspace.resolveExisting(99L, initial.runId())
                .resolve("persist.txt")));
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void approvedResumeContinuesExactlyOnceAndUsesRunSnapshot() {
        invoker.reset();
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"prepare","mode":{"type":"agent"},"agentName":"prepare"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"prepare","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(61L, 1L, 99L, "test", Map.of()));
        assertEquals("paused", initial.state());
        WorkflowRunPauseEntity pause = openPause(initial.runId());

        WorkflowGraph unrelated = parser.parse("""
                {"schemaVersion":"1.0","steps":[
                  {"name":"wrong","mode":{"type":"sequential"},"agentName":"wrong"}]}
                """);
        WorkflowResumer.Outcome first = resumer.resume(unrelated, pause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, first.kind());
        assertNotNull(first.finalResult());
        assertEquals("succeeded", first.finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
        assertEquals(0, invoker.invocationCount("wrong"));
        WorkflowRunStepEntity approval = step(initial.runId(), "approve", 0);
        assertEquals("succeeded", approval.getState());
        assertNotNull(approval.getOutputRef());
        assertNotNull(approval.getRoutesJson());

        WorkflowResumer.Outcome second = resumer.resume(unrelated, pause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals(WorkflowResumer.Outcome.Kind.ALREADY_RESOLVED, second.kind());
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void rejectedTargetedFixResetsApprovalAndRunsReworkOnce() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        invoker.respond("tail", "done");
        WorkflowGraph graph = targetedFixGraph();
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(62L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity firstPause = openPause(initial.runId());

        WorkflowResumer.Outcome rejected = resumer.resume(graph, firstPause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, rejected.kind());
        assertNotNull(rejected.finalResult());
        assertEquals("paused", rejected.finalResult().state());
        assertEquals(2, invoker.invocationCount("fix"));
        assertEquals(0, invoker.invocationCount("tail"));
        assertEquals(1, runs.selectById(initial.runId()).getCurrentReworkNo());
        assertEquals("succeeded", step(initial.runId(), "fix", 0).getState());
        assertEquals("succeeded", step(initial.runId(), "fix", 1).getState());
        assertEquals("paused", step(initial.runId(), "approve", 1).getState());
        assertEquals(1, step(initial.runId(), "approve", 1).getReworkNo());

        WorkflowRunPauseEntity secondPause = openPause(initial.runId());
        WorkflowResumer.Outcome approved = resumer.resume(graph, secondPause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", approved.finalResult().state());
        assertEquals(2, invoker.invocationCount("fix"));
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void fullRedoDoesNotResetInactiveConditionalBranch() {
        invoker.reset();
        invoker.respond("root", "root");
        invoker.respond("active", "active");
        invoker.respond("side", "side");
        invoker.respond("inactive", "inactive");
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"root","mode":{"type":"agent"},"agentName":"root"},
                  {"name":"active","mode":{"type":"agent"},"agentName":"active"},
                  {"name":"side","mode":{"type":"agent"},"agentName":"side"},
                  {"name":"inactive","mode":{"type":"agent"},"agentName":"inactive"},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"root","maxReworks":1,"reworkPolicy":"full_redo"}],
                 "edges":[{"from":"root","to":"active","kind":"success"},
                          {"from":"root","to":"side","kind":"success"},
                          {"from":"root","to":"inactive","kind":"conditional","expression":"{{ false }}"},
                          {"from":"active","to":"approve","kind":"success"},
                          {"from":"inactive","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"},
                          {"from":"side","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(63L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity firstPause = openPause(initial.runId());
        assertEquals(0, invoker.invocationCount("inactive"));

        WorkflowResumer.Outcome rejected = resumer.resume(graph, firstPause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals("paused", rejected.finalResult().state());
        assertEquals(2, invoker.invocationCount("root"));
        assertEquals(2, invoker.invocationCount("active"));
        assertEquals(1, invoker.invocationCount("side"));
        assertEquals("succeeded", step(initial.runId(), "side", 1).getState());
        assertEquals(0, invoker.invocationCount("inactive"));
        assertEquals(1, step(initial.runId(), "root", 1).getReworkNo());
        assertEquals(1, step(initial.runId(), "active", 1).getReworkNo());
        assertEquals(1, step(initial.runId(), "approve", 1).getReworkNo());
    }

    @Test
    void fullRedoReevaluatesConditionalBranchesDownstreamOfRejectedApproval() {
        invoker.reset();
        invoker.respond("root", "root");
        invoker.respond("yes", "yes");
        invoker.respond("no", "no");
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"root","mode":{"type":"agent"},"agentName":"root"},
                  {"name":"review","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "outputVar":"review","outputContentType":"json"},
                  {"name":"yes","mode":{"type":"agent"},"agentName":"yes"},
                  {"name":"no","mode":{"type":"agent"},"agentName":"no"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"root","maxReworks":1,"reworkPolicy":"full_redo"},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"root","to":"review","kind":"success"},
                          {"from":"review","to":"yes","kind":"conditional","expression":"{{ outputs.review.accepted }}"},
                          {"from":"review","to":"no","kind":"conditional","expression":"{{ outputs.review.accepted == false }}"},
                          {"from":"yes","to":"approve","kind":"success"},
                          {"from":"no","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(72L, 1L, 99L, "test", Map.of()));
        resumer.resume(graph, openPause(initial.runId(), "review").getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, "{\"accepted\":true}".getBytes());
        assertEquals(1, invoker.invocationCount("yes"));
        assertEquals(0, invoker.invocationCount("no"));
        WorkflowRunStepEntity previouslySkipped = new WorkflowRunStepEntity();
        previouslySkipped.setRunId(initial.runId());
        previouslySkipped.setStepIndex(3);
        previouslySkipped.setIterationIndex(0);
        previouslySkipped.setStepName("no");
        previouslySkipped.setState("skipped");
        previouslySkipped.setAttemptNo(1);
        previouslySkipped.setReworkNo(0);
        previouslySkipped.setNodeKind("AGENT");
        previouslySkipped.setGeneration(runs.selectById(initial.runId()).getLeaseGeneration());
        previouslySkipped.setStartedAt(java.time.LocalDateTime.now());
        previouslySkipped.setCompletedAt(java.time.LocalDateTime.now());
        steps.insert(previouslySkipped);

        resumer.resume(graph, openPause(initial.runId(), "approve").getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);
        resumer.resume(graph, openPause(initial.runId(), "review").getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, "{\"accepted\":false}".getBytes());

        assertEquals(1, invoker.invocationCount("yes"));
        assertEquals(1, invoker.invocationCount("no"));
        WorkflowResumer.Outcome finished = resumer.resume(graph,
                openPause(initial.runId(), "approve").getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", finished.finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void secondRejectionFailsWhenReworkBudgetExhausted() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        WorkflowGraph graph = targetedFixGraph();
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(64L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity firstPause = openPause(initial.runId());
        resumer.resume(graph, firstPause.getPauseToken(), WorkflowResumer.ResumeOutcome.REJECTED, null);
        WorkflowRunPauseEntity secondPause = openPause(initial.runId());

        WorkflowResumer.Outcome exhausted = resumer.resume(graph, secondPause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.FAILED, exhausted.kind());
        assertEquals("failed", runs.selectById(initial.runId()).getState());
        assertTrue(runs.selectById(initial.runId()).getErrorMessage().contains("reworks_exhausted"));
        assertEquals(2, invoker.invocationCount("fix"));
    }

    @Test
    void timeoutTerminatesWithoutRunningTail() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        invoker.respond("tail", "done");
        WorkflowGraph graph = targetedFixGraph();
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(65L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity pause = openPause(initial.runId());

        WorkflowResumer.Outcome timedOut = resumer.resume(graph, pause.getPauseToken(),
                WorkflowResumer.ResumeOutcome.TIMEOUT, null);

        assertEquals(WorkflowResumer.Outcome.Kind.FAILED, timedOut.kind());
        assertEquals("failed", runs.selectById(initial.runId()).getState());
        assertEquals(0, invoker.invocationCount("tail"));
        WorkflowRunStepEntity approval = step(initial.runId(), "approve", 0);
        assertEquals("failed", approval.getState());
        assertEquals(1, attempts.selectList(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, initial.runId())
                .eq(WorkflowDagAttemptEntity::getNodeName, "approve")).size());
    }

    @Test
    void targetedFixPreservesUnrelatedCompletedRoot() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        invoker.respond("unrelated", "kept");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"fix","mode":{"type":"agent"},"agentName":"fix"},
                  {"name":"unrelated","mode":{"type":"agent"},"agentName":"unrelated"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"fix","maxReworks":1,"reworkPolicy":"targeted_fix"}],
                 "edges":[{"from":"fix","to":"approve","kind":"success"},
                          {"from":"unrelated","to":"approve","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(66L, 1L, 99L, "test", Map.of()));
        resumer.resume(graph, openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);
        assertEquals(1, invoker.invocationCount("unrelated"));
        assertEquals("succeeded", step(initial.runId(), "unrelated", 1).getState());
        assertTrue(events.list(initial.runId(), 99L).stream().noneMatch(event ->
                "unrelated".equals(event.nodeName()) && event.payload().get("rework").equals(1)));
    }

    @Test
    void jsonApprovalPayloadRetainsTypeForConditionalRoute() {
        invoker.reset();
        invoker.respond("accepted-tail", "yes");
        invoker.respond("rejected-tail", "no");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "outputVar":"review","outputContentType":"json"},
                  {"name":"yes","mode":{"type":"agent"},"agentName":"accepted-tail"},
                  {"name":"no","mode":{"type":"agent"},"agentName":"rejected-tail"}],
                 "edges":[{"from":"approve","to":"yes","kind":"conditional","expression":"{{ outputs.review.accepted }}"},
                          {"from":"approve","to":"no","kind":"conditional","expression":"{{ outputs.review.accepted == false }}"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(67L, 1L, 99L, "test", Map.of()));
        WorkflowResumer.Outcome result = resumer.resume(graph, openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, "{\"accepted\":true}".getBytes());
        assertEquals("succeeded", result.finalResult().state());
        assertEquals(1, invoker.invocationCount("accepted-tail"));
        assertEquals(0, invoker.invocationCount("rejected-tail"));
    }

    @Test
    void timeoutRecordsAuthoritativeTerminalEvents() {
        invoker.reset();
        WorkflowGraph graph = targetedFixGraph();
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(68L, 1L, 99L, "test", Map.of()));
        resumer.resume(graph, openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.TIMEOUT, null);
        List<String> types = events.list(initial.runId(), 99L).stream()
                .map(WorkflowEvent::eventType).toList();
        assertTrue(types.contains("node_failed"));
        assertTrue(types.contains("run_completed"));
    }

    @Test
    void parallelApprovalsCanResumeIndependently() {
        invoker.reset();
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"b","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"a","to":"tail","kind":"success"},
                          {"from":"b","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(69L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity first = openPause(initial.runId());
        assertEquals("paused", resumer.resume(graph, first.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null).finalResult().state());
        WorkflowRunPauseEntity second = openPause(initial.runId());
        WorkflowResumer.Outcome result = resumer.resume(graph, second.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", result.finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void recoveryContinuesCommittedResumeWhileSiblingApprovalRemainsPaused() {
        invoker.reset();
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"b","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"a","to":"tail","kind":"success"},
                          {"from":"b","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(71L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity first = openPause(initial.runId(), "a");
        WorkflowRunPauseEntity sibling = openPause(initial.runId(), "b");
        WorkflowRunStepEntity approved = steps.selectById(first.getStepId());
        String outputRef = payloadStore.storeJson(99L, Map.of("outcome", "approved"));
        approved.setState("succeeded");
        approved.setOutputRef(outputRef);
        approved.setOutputContentType("json");
        approved.setRoutesJson("{\"routes\":{\"a\":[\"tail\"]},\"targets\":{\"tail\":true}}");
        steps.updateById(approved);
        WorkflowDagAttemptEntity attempt = attempts.selectOne(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, initial.runId())
                .eq(WorkflowDagAttemptEntity::getNodeName, "a"));
        attempt.setState("completed");
        attempt.setOutputRef(outputRef);
        attempts.updateById(attempt);
        first.setResumedAt(java.time.LocalDateTime.now());
        first.setResumeOutcome("approved");
        pauses.updateById(first);
        WorkflowRunEntity run = runs.selectById(initial.runId());
        run.setState("running");
        run.setLeaseOwner("crashed-resume");
        run.setLeaseExpiresAt(java.time.Instant.now().minusSeconds(60));
        runs.updateById(run);

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals("paused", runs.selectById(initial.runId()).getState());
        assertEquals(0, invoker.invocationCount("tail"));
        WorkflowResumer.Outcome result = resumer.resume(graph, sibling.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", result.finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void rejectingOneParallelApprovalKeepsSiblingPauseAndRunsRework() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        invoker.respond("tail", "done");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"fix","mode":{"type":"agent"},"agentName":"fix"},
                  {"name":"a","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"fix","maxReworks":1,"reworkPolicy":"targeted_fix"},
                  {"name":"b","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"fix","to":"a","kind":"success"},
                          {"from":"fix","to":"b","kind":"success"},
                          {"from":"a","to":"tail","kind":"success"},
                          {"from":"b","to":"tail","kind":"success"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(70L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity first = openPause(initial.runId(), "a");
        WorkflowRunPauseEntity sibling = openPause(initial.runId(), "b");

        WorkflowResumer.Outcome rejected = resumer.resume(graph, first.getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);
        assertEquals("paused", rejected.finalResult().state());
        assertEquals(2, invoker.invocationCount("fix"));
        assertEquals(0, invoker.invocationCount("tail"));
        WorkflowRunPauseEntity siblingAfter = pauses.selectById(sibling.getId());
        assertEquals("b", steps.selectById(siblingAfter.getStepId()).getStepName());
        assertEquals(0, siblingAfter.getReworkNo());

        assertEquals("paused", resumer.resume(graph, siblingAfter.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null).finalResult().state());
        assertEquals(0, invoker.invocationCount("tail"));
        WorkflowRunPauseEntity reworked = openPause(initial.runId(), "a");
        assertEquals("succeeded", resumer.resume(graph, reworked.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null).finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
    }

    @Test
    void rejectingParallelApprovalCarriesSiblingConditionalPause() {
        invoker.reset();
        invoker.respond("fix", "fixed");
        invoker.respond("tail", "done");
        invoker.respond("unused", "unused");
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"fix","mode":{"type":"agent"},"agentName":"fix"},
                  {"name":"a","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"fix","maxReworks":1,"reworkPolicy":"targeted_fix"},
                  {"name":"b","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]}},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"},
                  {"name":"unused","mode":{"type":"agent"},"agentName":"unused"}],
                 "edges":[{"from":"fix","to":"a","kind":"success"},
                          {"from":"fix","to":"b","kind":"success"},
                          {"from":"a","to":"tail","kind":"success"},
                          {"from":"b","to":"tail","kind":"conditional","expression":"{{ true }}"},
                          {"from":"b","to":"unused","kind":"conditional","expression":"{{ false }}"}]}
                """);
        WorkflowRunResult initial = router.run(graph, new WorkflowRunRequest(73L, 1L, 99L, "test", Map.of()));
        WorkflowRunPauseEntity first = openPause(initial.runId(), "a");
        WorkflowRunPauseEntity sibling = openPause(initial.runId(), "b");

        assertEquals("paused", resumer.resume(graph, first.getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null).finalResult().state());
        WorkflowRunPauseEntity carried = pauses.selectById(sibling.getId());
        assertEquals("b", steps.selectById(carried.getStepId()).getStepName());
        assertEquals(0, carried.getReworkNo());
        assertEquals("paused", resumer.resume(graph, carried.getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null).finalResult().state());
        assertEquals(0, invoker.invocationCount("tail"));

        WorkflowResumer.Outcome finished = resumer.resume(graph,
                openPause(initial.runId(), "a").getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);
        assertEquals("succeeded", finished.finalResult().state());
        assertEquals(1, invoker.invocationCount("tail"));
        assertEquals(0, invoker.invocationCount("unused"));
    }

    private static WorkflowGraph targetedFixGraph() {
        return new WorkflowParser(new com.fasterxml.jackson.databind.ObjectMapper()).parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"fix","mode":{"type":"agent"},"agentName":"fix"},
                  {"name":"approve","mode":{"type":"approval","approvalKind":"manager","approverChannels":["web"]},
                    "rejectTo":"fix","maxReworks":1,"reworkPolicy":"targeted_fix"},
                  {"name":"tail","mode":{"type":"agent"},"agentName":"tail"}],
                 "edges":[{"from":"fix","to":"approve","kind":"success"},
                          {"from":"approve","to":"tail","kind":"success"}]}
                """);
    }

    private WorkflowRunPauseEntity openPause(long runId) {
        WorkflowRunPauseEntity pause = pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .isNull(WorkflowRunPauseEntity::getResumedAt)
                .orderByDesc(WorkflowRunPauseEntity::getId)
                .last("LIMIT 1"));
        assertNotNull(pause);
        return pause;
    }

    private WorkflowRunPauseEntity openPause(long runId, String stepName) {
        WorkflowRunStepEntity row = steps.selectOne(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, runId)
                .eq(WorkflowRunStepEntity::getStepName, stepName)
                .orderByDesc(WorkflowRunStepEntity::getReworkNo)
                .orderByDesc(WorkflowRunStepEntity::getAttemptNo).last("LIMIT 1"));
        assertNotNull(row);
        WorkflowRunPauseEntity pause = pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .eq(WorkflowRunPauseEntity::getStepId, row.getId())
                .isNull(WorkflowRunPauseEntity::getResumedAt));
        assertNotNull(pause);
        return pause;
    }

    private WorkflowRunStepEntity step(long runId, String name, int reworkNo) {
        List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, runId)
                .eq(WorkflowRunStepEntity::getStepName, name)
                .eq(WorkflowRunStepEntity::getReworkNo, reworkNo)
                .orderByDesc(WorkflowRunStepEntity::getAttemptNo)
                .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }
}
