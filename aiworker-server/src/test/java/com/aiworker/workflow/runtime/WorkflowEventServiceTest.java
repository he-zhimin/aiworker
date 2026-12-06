package com.aiworker.workflow.runtime;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_events_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none"
})
class WorkflowEventServiceTest {

    @Autowired WorkflowEventService service;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowLeaseService leases;
    @Autowired JdbcTemplate jdbc;

    @Test
    void sequencesAreGapFreeAndAppendOnceIsIdempotent() {
        WorkflowRunEntity run = insertRun(99L);
        service.append(run.getId(), 99L, "run_started", null, Map.of("generation", 1));
        WorkflowEvent first = service.appendOnce(run.getId(), 99L, "event-a", "node_succeeded", "a", Map.of("generation", 2));
        WorkflowEvent replay = service.appendOnce(run.getId(), 99L, "event-a", "node_succeeded", "a", Map.of("generation", 2));
        assertEquals(first, replay);
        List<WorkflowEvent> events = service.list(run.getId(), 99L);
        assertEquals(2, events.size());
        assertEquals(1L, events.get(0).eventSeq());
        assertEquals(2L, events.get(1).eventSeq());
        assertThrows(UnsupportedOperationException.class, () -> events.clear());
    }

    @Test
    void concurrentAppendsReceiveUniqueContiguousSequences() throws Exception {
        WorkflowRunEntity run = insertRun(99L);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<WorkflowEvent>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int value = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return service.append(run.getId(), 99L, "node_started", "n" + value, Map.of("generation", value));
                }));
            }
            start.countDown();
            for (Future<WorkflowEvent> future : futures) {
                assertNotNull(future.get());
            }
            List<Long> sequences = service.list(run.getId(), 99L).stream().map(WorkflowEvent::eventSeq).toList();
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L), sequences);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void appendOnceCannotReuseGlobalEventIdForAnotherRun() {
        WorkflowRunEntity first = insertRun(99L);
        WorkflowRunEntity second = insertRun(99L);
        service.appendOnce(first.getId(), 99L, "global-event", "run_started", null, Map.of());
        assertThrows(IllegalStateException.class,
                () -> service.appendOnce(second.getId(), 99L, "global-event", "run_started", null, Map.of()));
        assertEquals(1, service.list(first.getId(), 99L).size());
        assertTrue(service.list(second.getId(), 99L).isEmpty());
    }

    @Test
    void crossWorkspaceAccessAndEventMutationsAreRejected() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowEvent event = service.append(run.getId(), 99L, "run_started", null, Map.of());
        assertThrows(IllegalStateException.class,
                () -> service.append(run.getId(), 100L, "run_started", null, Map.of()));
        assertThrows(IllegalStateException.class, () -> service.list(run.getId(), 100L));
        DataAccessException updateError = assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE aiworker_workflow_run_event SET event_type='tampered' WHERE event_id=?", event.eventId()));
        assertTrue(updateError.getMessage().contains("append-only"));
        DataAccessException deleteError = assertThrows(DataAccessException.class,
                () -> jdbc.update("DELETE FROM aiworker_workflow_run_event WHERE run_id=?", run.getId()));
        assertTrue(deleteError.getMessage().contains("append-only"));
    }

    @Test
    void leaseFencingRejectsStaleAndExpiredEventWriters() {
        WorkflowRunEntity run = insertRun(99L);
        Instant now = Instant.now();
        WorkflowLease oldLease = leases.acquire(run, "old", now);
        service.appendOnce(oldLease, "lease-event-a", "run_started", null, Map.of("generation", 1L));
        WorkflowLease newLease = leases.acquire(run, "new", now.plusSeconds(31));

        assertThrows(LeaseLostException.class,
                () -> service.append(oldLease, "node_started", "a", Map.of("generation", 1L)));
        assertThrows(LeaseLostException.class,
                () -> service.appendOnce(oldLease, "lease-event-b", "node_started", "a", Map.of("generation", 1L)));
        assertEquals(1, service.list(run.getId(), 99L).size());
        assertEquals(1L, service.list(run.getId(), 99L).get(0).eventSeq());

        WorkflowEvent event = service.appendOnce(newLease, "lease-event-b", "node_started", "a", Map.of("generation", 2L));
        assertEquals(2L, event.eventSeq());
        assertEquals(2L, event.payload().get("generation"));
        assertThrows(IllegalArgumentException.class,
                () -> service.append(newLease, "node_started", "a", Map.of("generation", 1L)));
        assertEquals(2, service.list(run.getId(), 99L).size());
    }

    @Test
    void payloadAcceptsOnlyEventMetadataAndRejectsSensitiveFields() {
        WorkflowRunEntity run = insertRun(99L);
        Map<String, Object> allowed = Map.of(
                "nodeKind", "agent", "attempt", 1, "generation", 3L,
                "dispatchKey", "run-1/node/1/0", "durationMs", 42L,
                "outputRef", "payload://artifact-1", "reason", "retry");
        WorkflowEvent event = service.append(run.getId(), 99L, "node_succeeded", "node", allowed);
        assertEquals(allowed, event.payload());
        assertThrows(IllegalArgumentException.class,
                () -> service.append(run.getId(), 99L, "node_started", "node", Map.of("prompt", "secret")));
        assertThrows(IllegalArgumentException.class,
                () -> service.append(run.getId(), 99L, "node_started", "node", Map.of("generation", Map.of("apiKey", "secret"))));
        assertEquals(1, service.list(run.getId(), 99L).size());
    }

    @Test
    void concurrentAppendOnceReplaysOneEvent() throws Exception {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease lease = leases.acquire(run, "owner", Instant.now());
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<WorkflowEvent>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return service.appendOnce(lease, "concurrent-event", "run_started", null,
                            Map.of("generation", 1));
                }));
            }
            start.countDown();
            WorkflowEvent first = futures.get(0).get();
            for (Future<WorkflowEvent> future : futures) {
                assertEquals(first, future.get());
            }
            assertEquals(1, service.list(run.getId(), 99L).size());
            assertEquals(1L, service.list(run.getId(), 99L).get(0).eventSeq());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void integerGenerationMatchesLeaseAndUnleasedDagWritesAreRejected() {
        WorkflowRunEntity run = insertRun(99L);
        run.setRuntimeVersion(DagRunSnapshotService.RUNTIME_VERSION);
        runs.updateById(run);
        Instant now = Instant.now();
        WorkflowLease lease = leases.acquire(run, "owner", now);
        service.append(lease, "node_started", "a", Map.of("generation", 1));
        assertThrows(IllegalStateException.class,
                () -> service.append(run.getId(), 99L, "run_started", null, Map.of()));
        assertThrows(IllegalStateException.class,
                () -> service.appendOnce(run.getId(), 99L, "raw", "run_started", null, Map.of()));
        assertEquals(1, service.list(run.getId(), 99L).size());
    }

    private WorkflowRunEntity insertRun(long workspaceId) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L);
        run.setRevisionId(1L);
        run.setWorkspaceId(workspaceId);
        run.setState("running");
        run.setTriggeredBy("test");
        runs.insert(run);
        return run;
    }
}
