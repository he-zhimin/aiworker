package com.aiworker.workflow.runtime;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_runner_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000"
})
class DagWorkflowRunnerIntegrationTest {
    @Autowired WorkflowRunner router;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired DagRecoveryService recovery;
    @Autowired WorkflowEventService events;
    @Autowired DagWorkflowStore store;
    @Autowired PayloadStore payloads;
    @Autowired DagRunSnapshotService snapshots;
    @Autowired RunWorkspaceService runWorkspace;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean DagNodeAdapterRegistry registry;

    @Test
    void completedAttemptIsNotReplayedAndUnconfirmedAttemptNeedsManualReview() {
        AtomicInteger aCalls = new AtomicInteger();
        AtomicInteger bCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("a".equals(step.name())) {
                aCalls.incrementAndGet();
                return StepResult.succeeded(null, "text", "a", "ok");
            }
            if (bCalls.incrementAndGet() == 1) throw new AssertionError("simulated crash");
            return StepResult.succeeded(null, "text", "b", "ok");
        }));
        String graph = graph("a", "b");

        assertThrows(AssertionError.class, () -> router.run(parser.parse(graph),
                new WorkflowRunRequest(1L, 1L, 99L, "test", Map.of())));
        long runId = latestRunId();
        assertNotNull(runs.selectById(runId).getLeaseExpiresAt());
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), runId);

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(1, aCalls.get());
        assertEquals(1, bCalls.get());
        WorkflowRunEntity run = runs.selectById(runId);
        assertEquals("failed", run.getState());
        assertTrue(run.getErrorMessage().contains("needs_manual_review"));
        assertNull(run.getLeaseOwner());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE run_id=?", Integer.class, runId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE state='needs_manual_review' AND run_id=?",
                Integer.class, runId));
    }

    @Test
    void parallelJoinMergesByStepIndexAndCompletesOnce() throws Exception {
        CountDownLatch branches = new CountDownLatch(2);
        AtomicInteger joinCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("b".equals(step.name()) || "c".equals(step.name())) {
                branches.countDown();
                try {
                    assertTrue(branches.await(5, TimeUnit.SECONDS), "branches did not run concurrently");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return StepResult.succeeded(null, "text", step.name(), "ok");
            }
            if ("d".equals(step.name())) {
                joinCalls.incrementAndGet();
                assertEquals("c", context.outputs().get("shared"));
                return StepResult.succeeded(null, "text", step.name(), String.valueOf(context.outputs().get("shared")));
            }
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"},"outputVar":"shared"},
                  {"name":"c","mode":{"type":"agent"},"outputVar":"shared"},
                  {"name":"d","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"c","kind":"success"},
                          {"from":"b","to":"d","kind":"success"},
                          {"from":"c","to":"d","kind":"success"}]}
                """);

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(2L, 1L, 99L, "test", Map.of()));
        assertEquals("succeeded", result.state());
        assertEquals(1, joinCalls.get());
        assertEquals(1, events.list(result.runId(), 99L).stream()
                .filter(event -> "run_completed".equals(event.eventType())).count());
        List<Long> sequences = events.list(result.runId(), 99L).stream().map(WorkflowEvent::eventSeq).toList();
        for (int i = 0; i < sequences.size(); i++) assertEquals(i + 1L, sequences.get(i));
        assertEquals("c", jdbc.queryForObject(
                "SELECT output_summary FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='d'",
                String.class, result.runId()));
    }

    @Test
    void failureRetryIsBoundedAndUsesDistinctAttempts() {
        AtomicInteger calls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if (calls.incrementAndGet() == 1) return StepResult.failed("transient");
            return StepResult.succeeded(null, "text", "recovered", "ok");
        }));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"maxAttempts":2}],
                 "edges":[]}
                """);

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(3L, 1L, 99L, "test", Map.of()));
        assertEquals("succeeded", result.state());
        assertEquals(2, calls.get());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE run_id=?",
                Integer.class, result.runId()));
    }

    @Test
    void staleGenerationCannotCompleteStepOrAttempt() {
        DagWorkflowStore store = this.store;
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(4L); run.setRevisionId(1L); run.setWorkspaceId(99L);
        run.setState("running"); run.setRuntimeVersion("dag-v2"); runs.insert(run);
        WorkflowLeaseService leases = new WorkflowLeaseService(runs, 30);
        Instant now = Instant.now();
        WorkflowLease oldLease = leases.acquire(run, "old", now);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(now.minusSeconds(1)), run.getId());
        WorkflowLease newLease = leases.acquire(run, "new", now);

        DagWorkflowStore fenced = store;
        assertThrows(LeaseLostException.class, () -> fenced.complete(oldLease, 1L, 1L, StepResult.succeeded(
                null, "text", "stale", "ok"), 1L));
        assertThrows(LeaseLostException.class, () -> fenced.finish(oldLease, "failed", null, "stale"));
        assertEquals("running", runs.selectById(run.getId()).getState());
        assertEquals("new", newLease.owner());
    }

    @Test
    void startupPersistsRunAndLeaseTogether() {
        String graphJson = graph("a");
        var graph = parser.parse(graphJson);
        var request = new WorkflowRunRequest(5L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        String snapshotRef = snapshots.store(snapshot, payloads);
        DagWorkflowStore.StartedRun started = store.start(request, snapshotRef, "mwf://99/input");
        assertNotNull(started.lease());
        assertTrue(started.lease().expiresAt().isAfter(Instant.now()));
        assertEquals("running", runs.selectById(started.run().getId()).getState());
    }

    @Test
    void failedAttemptIsNotReclaimedAfterRecovery() {
        AtomicInteger calls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            calls.incrementAndGet();
            return StepResult.failed("permanent");
        }));
        String graph = graph("a");
        WorkflowRunResult result = router.run(parser.parse(graph), new WorkflowRunRequest(6L, 1L, 99L, "test", Map.of()));
        assertEquals("failed", result.state());
        jdbc.update("UPDATE aiworker_workflow_run SET state='running', completed_at=NULL, error_message=NULL, lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), result.runId());
        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(1, calls.get());
        assertEquals("failed", runs.selectById(result.runId()).getState());
    }

    @Test
    void retryStopsAtMaxAttempts() {
        AtomicInteger calls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            calls.incrementAndGet();
            return StepResult.failed("permanent");
        }));
        String graph = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"maxAttempts":2}],
                 "edges":[]}
                """;

        WorkflowRunResult result = router.run(parser.parse(graph),
                new WorkflowRunRequest(7L, 1L, 99L, "test", Map.of()));
        assertEquals("failed", result.state());
        assertEquals(2, calls.get());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE run_id=? AND state='failed'",
                Integer.class, result.runId()));
    }

    @Test
    void artifactContractViolationFailsRunAndPersistsNoArtifacts() {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) ->
                StepResult.succeeded(null, "text", "ok", "ok")));
        String graph = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},
                   "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":1024,
                     "files":[{"path":"out/missing.md"}]}}],
                 "edges":[]}
                """;

        WorkflowRunResult result = router.run(parser.parse(graph),
                new WorkflowRunRequest(9L, 1L, 99L, "test", Map.of()));

        assertEquals("failed", result.state());
        String stepError = jdbc.queryForObject("""
                SELECT error_message FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'
                """, String.class, result.runId());
        assertTrue(stepError.contains("artifact contract violated"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_run_artifact WHERE run_id=?",
                Integer.class, result.runId()));
    }

    @Test
    void artifactContractCollectsDeclaredFilesWithManifest() {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            try {
                Path workspace = runWorkspace.ensure(context.workspaceId(), context.runId());
                Files.createDirectories(workspace.resolve("out"));
                Files.writeString(workspace.resolve("out/report.md"), "hello");
            } catch (java.io.IOException e) {
                throw new UncheckedIOException(e);
            }
            return StepResult.succeeded(null, "text", "ok", "ok");
        }));
        String graph = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},
                   "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":1024,
                     "files":[{"path":"out/report.md"}]}}],
                 "edges":[]}
                """;

        WorkflowRunResult result = router.run(parser.parse(graph),
                new WorkflowRunRequest(10L, 1L, 99L, "test", Map.of()));

        assertEquals("succeeded", result.state());
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT node_name, attempt_no, rework_no, media_type, byte_size, sha256, required
                FROM aiworker_workflow_run_artifact WHERE run_id=?
                """, result.runId());
        assertEquals("a", row.get("node_name"));
        assertEquals(1, ((Number) row.get("attempt_no")).intValue());
        assertEquals(0, ((Number) row.get("rework_no")).intValue());
        assertEquals("text/markdown", row.get("media_type"));
        assertEquals(5L, ((Number) row.get("byte_size")).longValue());
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                row.get("sha256"));
        assertEquals(true, row.get("required"));
    }

    @Test
    void skippedAttemptIsNotReplayedOrActivatedDuringRecovery() {
        AtomicInteger aCalls = new AtomicInteger();
        AtomicInteger bCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("a".equals(step.name())) {
                aCalls.incrementAndGet();
                return StepResult.skipped("not needed");
            }
            if (bCalls.incrementAndGet() == 1) throw new AssertionError("simulated crash");
            return StepResult.succeeded(null, "text", "b", "ok");
        }));
        String graph = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[]}
                """;
        assertThrows(AssertionError.class, () -> router.run(parser.parse(graph),
                new WorkflowRunRequest(8L, 1L, 99L, "test", Map.of())));
        long runId = latestRunId();
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), runId);

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(1, aCalls.get());
        assertEquals(1, bCalls.get());
        assertEquals("failed", runs.selectById(runId).getState());
        assertEquals("skipped", jdbc.queryForObject(
                "SELECT state FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'",
                String.class, runId));
    }

    @Test
    void parallelBatchCompletesSiblingsBeforePausingRun() {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("a".equals(step.name())) {
                Long stepId = jdbc.queryForObject("""
                        SELECT id FROM aiworker_workflow_run_step
                        WHERE run_id=? AND step_name='a' AND attempt_no=1
                        """, Long.class, execution.lease().runId());
                jdbc.update("""
                        INSERT INTO aiworker_workflow_run_pause
                          (id,run_id,step_id,pause_kind,pause_token,paused_at,attempt_no,rework_no)
                        VALUES (?,?,?,?,?,?,?,?)
                        """, -execution.lease().runId() - 1, execution.lease().runId(), stepId,
                        "await_approval", "pause-token", java.sql.Timestamp.from(Instant.now()), 1, 0);
                return StepResult.paused("pause-token", "waiting");
            }
            return StepResult.succeeded(null, "text", "b", "ok");
        }));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[]}
                """);

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(16L, 1L, 99L, "test", Map.of()));
        assertEquals("paused", result.state());
        assertEquals("waiting", result.errorMessage());
        assertEquals("paused", runs.selectById(result.runId()).getState());
        assertEquals("paused", jdbc.queryForObject(
                "SELECT state FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'",
                String.class, result.runId()));
        assertEquals("succeeded", jdbc.queryForObject(
                "SELECT state FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='b'",
                String.class, result.runId()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_run_pause WHERE run_id=? AND pause_token='pause-token' AND attempt_no=1",
                Integer.class, result.runId()));
    }

    @Test
    void parallelConditionalRouteSeesSiblingOutputsFromSameBatch() {
        AtomicInteger dCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("d".equals(step.name())) dCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", "c".equals(step.name()) ? "true" : "ok", "ok");
        }));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"},"outputVar":"sibling"},
                  {"name":"d","mode":{"type":"agent"}}],
                 "edges":[{"from":"b","to":"d","kind":"conditional","expression":"{{ outputs.sibling }}"},
                          {"from":"c","to":"d","kind":"success"}]}
                """);

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(14L, 1L, 99L, "test", Map.of()));
        assertEquals("succeeded", result.state());
        assertEquals(1, dCalls.get());
    }

    @Test
    void legacyConditionalRouteWithoutSnapshotFailsClosed() {
        AtomicInteger cCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("c".equals(step.name())) cCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ not outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(15L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        String snapshotRef = snapshots.store(snapshot, payloads);
        var started = store.start(request, snapshotRef, "mwf://99/input");
        String trueRef = payloads.storeString(99L, "true", "text/plain");
        String falseRef = payloads.storeString(99L, "false", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                trueRef, "text", 1, 0, "AGENT", 1);
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 2, started.run().getId(), 1, 0, "b", "succeeded",
                falseRef, "text", 1, 0, "AGENT", 1);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, cCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("persisted route missing"));
    }

    @Test
    void legacyFailedConditionalRouteWithoutSnapshotFailsClosed() {
        AtomicInteger cCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("c".equals(step.name())) cCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", "c", "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"c","kind":"failure"}]}
                """);
        var request = new WorkflowRunRequest(17L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,error_message,attempt_no,rework_no,node_kind,generation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "failed",
                "permanent", 1, 0, "AGENT", 1);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, cCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("persisted route missing"));
    }

    @Test
    void nullRouteTargetFailsClosedAsInvalidRouteState() {
        AtomicInteger bCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            bCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", "b", "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(19L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        String trueRef = payloads.storeString(99L, "true", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                trueRef, "text", 1, 0, "AGENT", 1, "{\"routes\":{\"a\":null},\"targets\":{\"b\":true}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, bCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("invalid persisted route"));
    }

    @Test
    void incompleteSuccessRouteFailsClosed() {
        AtomicInteger successorCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            successorCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(20L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        String trueRef = payloads.storeString(99L, "true", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                trueRef, "text", 1, 0, "AGENT", 1, "{\"routes\":{\"a\":[]},\"targets\":{\"b\":false,\"c\":false}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, successorCalls.get());
        assertEquals("failed", runs.selectById(started.run().getId()).getState());
    }

    @Test
    void emptyConditionalRouteRemainsValidWhenNoSuccessEdge() {
        AtomicInteger successorCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            successorCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(22L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        String falseRef = payloads.storeString(99L, "false", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                falseRef, "text", 1, 0, "AGENT", 1, "{\"routes\":{\"a\":[]},\"targets\":{\"b\":false}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, successorCalls.get());
        assertEquals("succeeded", runs.selectById(started.run().getId()).getState());
    }

    @Test
    void conditionalRouteDecisionMismatchFailsClosed() {
        AtomicInteger successorCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            successorCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(24L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        String trueRef = payloads.storeString(99L, "true", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                trueRef, "text", 1, 0, "AGENT", 1,
                "{\"routes\":{\"a\":[]},\"targets\":{\"b\":true}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, successorCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("route decision mismatch"));
    }

    @Test
    void failedRouteCannotPointToSuccessEdge() {
        AtomicInteger successorCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            successorCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"c","kind":"failure"}]}
                """);
        var request = new WorkflowRunRequest(21L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,error_message,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "failed",
                "permanent", 1, 0, "AGENT", 1, "{\"routes\":{\"a\":[\"b\"]},\"targets\":{\"b\":true,\"c\":false}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, successorCalls.get());
        assertEquals("failed", runs.selectById(started.run().getId()).getState());
    }

    @Test
    void invalidPersistedStepStateFailsClosed() {
        AtomicInteger adapterCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            adapterCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"}]}
                """);
        var request = new WorkflowRunRequest(23L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "bogus",
                1, 0, "AGENT", 1, "{\"routes\":{\"a\":[]},\"targets\":{\"b\":false}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());
        WorkflowRunEntity expired = runs.selectById(started.run().getId());
        assertEquals("dag-v2", expired.getRuntimeVersion());
        assertEquals("running", expired.getState());
        assertTrue(expired.getLeaseExpiresAt().isBefore(Instant.now()));
        assertFalse(runs.selectExpiredRunning(Instant.now(), 50).isEmpty());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, adapterCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("invalid persisted step state"));
    }

    @Test
    void persistedStepIdentityMismatchFailsClosed() {
        AtomicInteger adapterCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            adapterCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"}]}
                """);
        var request = new WorkflowRunRequest(25L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        String outputRef = payloads.storeString(99L, "ok", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 1, 0, "a", "succeeded",
                outputRef, "text", 1, 0, "AGENT", 1);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, adapterCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("persisted step identity mismatch"));
    }

    @Test
    void succeededStepWithoutOutputFailsClosed() {
        AtomicInteger adapterCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            adapterCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}}],
                 "edges":[]}
                """);
        var request = new WorkflowRunRequest(26L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                1, 0, "AGENT", 1, "{\"routes\":{\"a\":[]},\"targets\":{}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, adapterCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("persisted output missing"));
    }

    @Test
    void nullPersistedStepStateFailsClosed() {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) ->
                StepResult.succeeded(null, "text", step.name(), "ok")));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}}],
                 "edges":[]}
                """);
        var request = new WorkflowRunRequest(27L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request,
                new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,attempt_no,
                   rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", null,
                1, 0, "AGENT", 1, "{\"routes\":{\"a\":[]},\"targets\":{}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("invalid persisted step state"));
    }

    @Test
    void unreadableSucceededOutputFailsClosed() {
        AtomicInteger adapterCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            adapterCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}}],
                 "edges":[]}
                """);
        var request = new WorkflowRunRequest(28L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request,
                new com.fasterxml.jackson.databind.ObjectMapper());
        var started = store.start(request, snapshots.store(snapshot, payloads), "mwf://99/input");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,
                   output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                "mwf://99/missing", "text", 1, 0, "AGENT", 1,
                "{\"routes\":{\"a\":[]},\"targets\":{}}");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, adapterCalls.get());
        WorkflowRunEntity recovered = runs.selectById(started.run().getId());
        assertEquals("failed", recovered.getState());
        assertTrue(recovered.getErrorMessage().contains("persisted output unreadable"));
    }

    @Test
    void interruptedBatchDoesNotPersistFabricatedRoutes() {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("b".equals(step.name())) throw new AssertionError("simulated crash");
            return StepResult.succeeded(null, "text", "true", "ok");
        }));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"c","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);

        assertThrows(AssertionError.class, () -> router.run(graph,
                new WorkflowRunRequest(18L, 1L, 99L, "test", Map.of())));
        long runId = latestRunId();
        assertNull(jdbc.queryForObject(
                "SELECT routes_json FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'",
                String.class, runId));
    }

    @Test
    void conditionalRouteIsPersistedWithCompletedStep() throws Exception {
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) ->
                StepResult.succeeded(null, "text", "a".equals(step.name()) ? "true" : "ok", "ok")));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ not outputs.ok }}"}]}
                """);

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(13L, 1L, 99L, "test", Map.of()));
        assertEquals("succeeded", result.state());
        var persisted = new com.fasterxml.jackson.databind.ObjectMapper().readTree(jdbc.queryForObject(
                "SELECT routes_json FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'",
                String.class, result.runId()));
        assertEquals("b", persisted.path("routes").path("a").get(0).asText());
        assertTrue(persisted.path("targets").path("b").asBoolean());
        assertFalse(persisted.path("targets").path("c").asBoolean());
    }

    @Test
    void conditionalRoutesAreRestoredFromPersistedSteps() {
        AtomicInteger cCalls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            if ("c".equals(step.name())) cCalls.incrementAndGet();
            return StepResult.succeeded(null, "text", step.name(), "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ not outputs.ok }}"}]}
                """);
        var request = new WorkflowRunRequest(12L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        String snapshotRef = snapshots.store(snapshot, payloads);
        var started = store.start(request, snapshotRef, "mwf://99/input");
        String trueRef = payloads.storeString(99L, "true", "text/plain");
        String falseRef = payloads.storeString(99L, "false", "text/plain");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation,routes_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 1, started.run().getId(), 0, 0, "a", "succeeded",
                trueRef, "text", 1, 0, "AGENT", 1, "{\"routes\":{\"a\":[\"b\"]},\"targets\":{\"b\":true,\"c\":false}}");
        jdbc.update("""
                INSERT INTO aiworker_workflow_run_step
                  (id,run_id,step_index,iteration_index,step_name,state,output_ref,output_content_type,attempt_no,rework_no,node_kind,generation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, -started.run().getId() - 2, started.run().getId(), 1, 0, "b", "succeeded",
                falseRef, "text", 1, 0, "AGENT", 1);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(0, cCalls.get());
        assertEquals("succeeded", runs.selectById(started.run().getId()).getState());
    }

    @Test
    void longNodeNameAndLogicalAttemptIdentityArePersisted() {
        String nodeName = "a".repeat(255);
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) ->
                StepResult.succeeded(null, "text", nodeName, "ok")));
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"%s","mode":{"type":"agent"}}],
                 "edges":[]}
                """.formatted(nodeName));

        WorkflowRunResult result = router.run(graph, new WorkflowRunRequest(11L, 1L, 99L, "test", Map.of()));
        assertEquals("succeeded", result.state());
        assertEquals(nodeName, jdbc.queryForObject(
                "SELECT step_name FROM aiworker_workflow_run_step WHERE run_id=?",
                String.class, result.runId()));
        assertTrue(jdbc.queryForObject(
                "SELECT CHAR_LENGTH(dispatch_key) FROM aiworker_workflow_dag_attempt WHERE run_id=?",
                Integer.class, result.runId()) > 255);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () -> jdbc.update(
                "INSERT INTO aiworker_workflow_run_step (id,run_id,step_index,iteration_index,step_name,attempt_no,rework_no) VALUES (?,?,?,?,?,?,?)",
                -result.runId(), result.runId(), 0, 0, nodeName, 1, 0));
    }

    @Test
    void recoveryContinuesRemainingRetryBudgetAfterFailedAttempt() {
        AtomicInteger calls = new AtomicInteger();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            calls.incrementAndGet();
            return StepResult.succeeded(null, "text", "recovered", "ok");
        }));
        var graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"maxAttempts":2}],
                 "edges":[]}
                """);
        var request = new WorkflowRunRequest(10L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        String snapshotRef = snapshots.store(snapshot, payloads);
        var started = store.start(request, snapshotRef, "mwf://99/input");
        var claim = store.claim(started.lease(), graph.steps().get(0), 0, 1, 0);
        store.complete(started.lease(), claim, StepResult.failed("transient"), 1);
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());

        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(1, calls.get());
        assertEquals("succeeded", runs.selectById(started.run().getId()).getState());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM aiworker_workflow_dag_attempt WHERE run_id=?",
                Integer.class, started.run().getId()));
        assertEquals(2, jdbc.queryForObject(
                "SELECT MAX(attempt_no) FROM aiworker_workflow_run_step WHERE run_id=? AND step_name='a'",
                Integer.class, started.run().getId()));
    }

    @Test
    void concurrentRecoveryUsesDistinctFencingTokens() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var owners = new java.util.concurrent.CopyOnWriteArrayList<String>();
        when(registry.adapter(NodeKind.AGENT)).thenReturn(adapter((step, context, execution) -> {
            calls.incrementAndGet();
            owners.add(jdbc.queryForObject("SELECT lease_owner FROM aiworker_workflow_run WHERE id=?",
                    String.class, context.runId()));
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("release timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return StepResult.succeeded(null, "text", "a", "ok");
        }));
        var graph = parser.parse(graph("a"));
        var request = new WorkflowRunRequest(9L, 1L, 99L, "test", Map.of());
        DagRunSnapshot snapshot = snapshots.capture(graph, request, new com.fasterxml.jackson.databind.ObjectMapper());
        String snapshotRef = snapshots.store(snapshot, payloads);
        var started = store.start(request, snapshotRef, "mwf://99/input");
        jdbc.update("UPDATE aiworker_workflow_run SET lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(recovery::recoverExpiredRuns);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = executor.submit(recovery::recoverExpiredRuns);
            try {
                second.get(5, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            assertEquals(1, first.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, calls.get());
        jdbc.update("DELETE FROM aiworker_workflow_dag_attempt WHERE run_id=?", started.run().getId());
        jdbc.update("DELETE FROM aiworker_workflow_run_step WHERE run_id=?", started.run().getId());
        jdbc.update("UPDATE aiworker_workflow_run SET state='running', completed_at=NULL, error_message=NULL, lease_expires_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(1)), started.run().getId());
        assertEquals(1, recovery.recoverExpiredRuns());
        assertEquals(2, calls.get());
        assertEquals(2, owners.size());
        assertNotEquals(owners.get(0), owners.get(1));
        assertTrue(owners.stream().allMatch(owner -> owner.startsWith("recovery-" + started.run().getId() + "-")));
        assertEquals("succeeded", runs.selectById(started.run().getId()).getState());
        assertEquals(1, events.list(started.run().getId(), 99L).stream()
                .filter(event -> "run_started".equals(event.eventType())).count());
    }

    private static DagNodeAdapter adapter(NodeExecution execution) {
        return new DagNodeAdapter() {
            public NodeKind nodeKind() { return NodeKind.AGENT; }
            public StepResult execute(com.aiworker.workflow.compiler.ir.WorkflowStep step,
                                      WorkflowRunContext context, DagExecution dispatch) {
                return execution.execute(step, context, dispatch);
            }
        };
    }

    private static String graph(String... names) {
        StringBuilder json = new StringBuilder("{\"schemaVersion\":\"2.0\",\"steps\":[");
        for (int i = 0; i < names.length; i++) {
            if (i > 0) json.append(',');
            json.append("{\"name\":\"").append(names[i]).append("\",\"mode\":{\"type\":\"agent\"}}");
        }
        json.append("],\"edges\":[");
        for (int i = 1; i < names.length; i++) {
            if (i > 1) json.append(',');
            json.append("{\"from\":\"").append(names[i - 1]).append("\",\"to\":\"")
                    .append(names[i]).append("\",\"kind\":\"success\"}");
        }
        return json.append("]}").toString();
    }

    private long latestRunId() {
        return jdbc.queryForObject("SELECT MAX(id) FROM aiworker_workflow_run", Long.class);
    }

    private interface NodeExecution {
        StepResult execute(com.aiworker.workflow.compiler.ir.WorkflowStep step,
                           WorkflowRunContext context, DagExecution execution);
    }
}
