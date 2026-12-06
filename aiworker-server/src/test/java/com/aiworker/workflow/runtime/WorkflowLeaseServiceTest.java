package com.aiworker.workflow.runtime;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_lease_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.lease-seconds=30"
})
class WorkflowLeaseServiceTest {

    @Autowired WorkflowLeaseService service;
    @Autowired WorkflowRunMapper runs;
    @Autowired JdbcTemplate jdbc;

    private static final Instant NOW = Instant.parse("2026-12-02T00:00:00Z");

    @Test
    void sameOwnerAcquireIsIdempotentAndRenewExtendsExpiry() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease first = service.acquire(run, "owner-a", NOW);
        WorkflowLease replay = service.acquire(run, "owner-a", NOW.plusSeconds(1));
        assertEquals(first, replay);
        assertEquals(1L, first.generation());
        assertEquals(NOW.plusSeconds(30), first.expiresAt());

        WorkflowLease renewed = service.renew(first, NOW.plusSeconds(5));
        assertEquals(first.generation(), renewed.generation());
        assertEquals(NOW.plusSeconds(35), renewed.expiresAt());
        assertTrue(service.isCurrent(renewed, NOW.plusSeconds(6)));
    }

    @Test
    void liveLeaseRejectsAnotherOwnerAndConcurrentAcquireHasOneWinner() throws Exception {
        WorkflowRunEntity run = insertRun(99L);
        service.acquire(run, "owner-a", NOW);
        LeaseBusyException error = assertThrows(LeaseBusyException.class,
                () -> service.acquire(run, "owner-b", NOW.plusSeconds(1)));
        assertTrue(error.getMessage().contains(Long.toString(run.getId())));
        assertTrue(error.getMessage().contains("owner-a"));

        jdbc.update("UPDATE aiworker_workflow_run SET lease_owner=NULL, lease_expires_at=NULL WHERE id=?", run.getId());
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<WorkflowLease>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String owner = "owner-" + i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return service.acquire(run, owner, NOW);
                }));
            }
            start.countDown();
            int acquired = 0;
            int busy = 0;
            for (Future<WorkflowLease> future : futures) {
                try {
                    assertNotNull(future.get());
                    acquired++;
                } catch (java.util.concurrent.ExecutionException e) {
                    assertInstanceOf(LeaseBusyException.class, e.getCause());
                    busy++;
                }
            }
            assertEquals(1, acquired);
            assertEquals(7, busy);
            assertEquals(2L, runs.selectById(run.getId()).getLeaseGeneration());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredLeaseCanBeTakenAndOldGenerationCannotWrite() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease oldLease = service.acquire(run, "old", NOW);
        WorkflowLease newLease = service.acquire(run, "new", NOW.plusSeconds(31));
        assertEquals(2L, newLease.generation());
        assertThrows(LeaseLostException.class, () -> service.renew(oldLease, NOW.plusSeconds(31)));
        assertThrows(LeaseLostException.class, () -> service.release(oldLease));
        assertFalse(service.isCurrent(oldLease, NOW.plusSeconds(31)));
        assertThrows(LeaseLostException.class,
                () -> service.requireCurrent(oldLease, NOW.plusSeconds(31)));
        assertDoesNotThrow(() -> service.requireCurrent(newLease, NOW.plusSeconds(31)));
        assertEquals("new", runs.selectById(run.getId()).getLeaseOwner());
    }

    @Test
    void expiredLeaseCannotBeRenewedBeforeTakeover() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease lease = service.acquire(run, "owner-a", NOW);
        assertThrows(LeaseLostException.class, () -> service.renew(lease, NOW.plusSeconds(31)));
        assertThrows(LeaseLostException.class, () -> service.requireCurrent(lease, NOW.plusSeconds(31)));
        assertFalse(service.isCurrent(lease, NOW.plusSeconds(31)));
        assertEquals(1L, runs.selectById(run.getId()).getLeaseGeneration());
    }

    @Test
    void releaseAndStateChangesFenceOldOwners() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease first = service.acquire(run, "owner-a", NOW);
        jdbc.update("UPDATE aiworker_workflow_run SET state='succeeded' WHERE id=?", run.getId());
        assertThrows(LeaseLostException.class, () -> service.renew(first, NOW.plusSeconds(1)));
        assertThrows(LeaseLostException.class, () -> service.release(first));
        assertFalse(service.isCurrent(first, NOW.plusSeconds(1)));

        WorkflowRunEntity active = insertRun(100L);
        WorkflowLease lease = service.acquire(active, "owner-a", NOW);
        service.release(lease);
        assertNull(runs.selectById(active.getId()).getLeaseOwner());
        assertNull(runs.selectById(active.getId()).getLeaseExpiresAt());
        assertThrows(LeaseLostException.class, () -> service.requireCurrent(lease, NOW.plusSeconds(1)));
    }

    @Test
    void expiredLeaseCannotBeClaimedAfterRunLeavesRunningState() {
        WorkflowRunEntity run = insertRun(99L);
        service.acquire(run, "owner-a", NOW);
        jdbc.update("UPDATE aiworker_workflow_run SET state='paused' WHERE id=?", run.getId());
        int updated = runs.claimExpiredLease(run.getId(), 99L, "owner-b", 1L,
                NOW.plusSeconds(31), NOW.plusSeconds(61));
        assertEquals(0, updated);
        assertEquals("owner-a", runs.selectById(run.getId()).getLeaseOwner());
        assertEquals("paused", runs.selectById(run.getId()).getState());
    }

    @Test
    void crossWorkspaceAndNonRunningRunsAreRejected() {
        WorkflowRunEntity run = insertRun(99L);
        WorkflowLease lease = service.acquire(run, "owner-a", NOW);
        assertThrows(IllegalStateException.class, () -> service.acquire(run, "owner-a", NOW, 100L));
        assertThrows(LeaseLostException.class, () -> service.renew(
                new WorkflowLease(run.getId(), 100L, lease.owner(), lease.generation(), lease.expiresAt()), NOW));
        assertThrows(LeaseLostException.class, () -> service.release(
                new WorkflowLease(run.getId(), 100L, lease.owner(), lease.generation(), lease.expiresAt())));

        WorkflowRunEntity pending = insertRun(101L);
        pending.setState("pending");
        runs.updateById(pending);
        assertThrows(IllegalStateException.class, () -> service.acquire(pending, "owner-a", NOW));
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
