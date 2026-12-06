package com.aiworker.workflow.runtime;

import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DagRecoveryServiceTest {
    @Mock DagWorkflowRunner runner;
    @Mock WorkflowRunMapper runs;
    @Mock WorkflowLeaseService leases;
    @Mock WorkflowDagAttemptMapper attempts;
    @Mock WorkflowRunStepMapper steps;
    @Mock WorkflowRunPauseMapper pauses;
    @Mock DagRunSnapshotService snapshots;
    @Mock PayloadStore payloads;

    @Test
    void leaseRaceDoesNotAbortRemainingBatch() {
        WorkflowRunEntity first = run(1L);
        WorkflowRunEntity second = run(2L);
        WorkflowLease lease = new WorkflowLease(2L, 99L, "recovery-2", 2, Instant.parse("2026-12-02T00:00:10Z"));
        DagRunSnapshot snapshot = new DagRunSnapshot("dag-v2", "2.0", "{}", Map.of(), 99L, 1L, 1L);
        Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC);
        when(runs.selectExpiredRunning(any(), anyInt())).thenReturn(List.of(first, second));
        when(leases.acquire(eq(first), anyString(), any())).thenThrow(new LeaseBusyException("busy"));
        when(leases.acquire(eq(second), anyString(), any())).thenReturn(lease);
        when(snapshots.load(eq(second), eq(payloads), any(ObjectMapper.class))).thenReturn(snapshot);
        when(attempts.selectCount(any())).thenReturn(0L);
        when(runner.execute(snapshot, lease)).thenReturn(new WorkflowRunResult(2L, "succeeded", null, null));
        DagRecoveryService recovery = new DagRecoveryService(runner, runs, leases, attempts, steps, pauses,
                snapshots, payloads, new ObjectMapper(), 50, clock);

        assertEquals(1, recovery.recoverExpiredRuns());
        verify(runner).execute(snapshot, lease);
    }

    @Test
    void unconfirmedAttemptFailsBeforeSnapshotLoad() {
        WorkflowRunEntity run = run(3L);
        WorkflowLease lease = new WorkflowLease(3L, 99L, "recovery-3", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC);
        when(runs.selectExpiredRunning(any(), anyInt())).thenReturn(List.of(run));
        when(leases.acquire(eq(run), anyString(), any())).thenReturn(lease);
        when(attempts.selectCount(any())).thenReturn(1L);
        when(runner.failForManualReview(lease)).thenReturn(new WorkflowRunResult(3L, "failed", null, "review"));
        DagRecoveryService recovery = new DagRecoveryService(runner, runs, leases, attempts, steps, pauses,
                snapshots, payloads, new ObjectMapper(), 50, clock);

        assertEquals(1, recovery.recoverExpiredRuns());
        verify(runner).failForManualReview(lease);
        verifyNoInteractions(snapshots, payloads);
    }

    @Test
    void corruptSnapshotDoesNotAbortRemainingBatch() {
        WorkflowRunEntity first = run(4L);
        WorkflowRunEntity second = run(5L);
        WorkflowLease firstLease = new WorkflowLease(4L, 99L, "recovery-4", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        WorkflowLease secondLease = new WorkflowLease(5L, 99L, "recovery-5", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        DagRunSnapshot snapshot = new DagRunSnapshot("dag-v2", "2.0", "{}", Map.of(), 99L, 1L, 1L);
        Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC);
        when(runs.selectExpiredRunning(any(), anyInt())).thenReturn(List.of(first, second));
        when(leases.acquire(eq(first), anyString(), any())).thenReturn(firstLease);
        when(leases.acquire(eq(second), anyString(), any())).thenReturn(secondLease);
        when(attempts.selectCount(any())).thenReturn(0L);
        when(snapshots.load(eq(first), eq(payloads), any(ObjectMapper.class)))
                .thenThrow(new SnapshotMismatchException("bad snapshot"));
        when(snapshots.load(eq(second), eq(payloads), any(ObjectMapper.class))).thenReturn(snapshot);
        when(runner.fail(firstLease, "bad snapshot")).thenReturn(new WorkflowRunResult(4L, "failed", null, "bad snapshot"));
        when(runner.execute(snapshot, secondLease)).thenReturn(new WorkflowRunResult(5L, "succeeded", null, null));
        DagRecoveryService recovery = new DagRecoveryService(runner, runs, leases, attempts, steps, pauses,
                snapshots, payloads, new ObjectMapper(), 50, clock);

        assertEquals(2, recovery.recoverExpiredRuns());
        verify(runner).fail(firstLease, "bad snapshot");
        verify(runner).execute(snapshot, secondLease);
    }

    @Test
    void transientFailureDoesNotAbortRemainingBatchAndDefersRetry() {
        WorkflowRunEntity first = run(6L);
        WorkflowRunEntity second = run(7L);
        WorkflowLease firstLease = new WorkflowLease(6L, 99L, "recovery-6", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        WorkflowLease secondLease = new WorkflowLease(7L, 99L, "recovery-7", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        DagRunSnapshot snapshot = new DagRunSnapshot("dag-v2", "2.0", "{}", Map.of(), 99L, 1L, 1L);
        Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC);
        when(runs.selectExpiredRunning(any(), anyInt())).thenReturn(List.of(first, second));
        when(leases.acquire(eq(first), anyString(), any())).thenReturn(firstLease);
        when(leases.acquire(eq(second), anyString(), any())).thenReturn(secondLease);
        when(attempts.selectCount(any())).thenReturn(0L);
        when(snapshots.load(eq(first), eq(payloads), any(ObjectMapper.class)))
                .thenThrow(new IllegalStateException("transient"));
        when(snapshots.load(eq(second), eq(payloads), any(ObjectMapper.class))).thenReturn(snapshot);
        when(leases.isCurrent(firstLease)).thenReturn(true);
        when(runner.execute(snapshot, secondLease)).thenReturn(new WorkflowRunResult(7L, "succeeded", null, null));
        DagRecoveryService recovery = new DagRecoveryService(runner, runs, leases, attempts, steps, pauses,
                snapshots, payloads, new ObjectMapper(), 50, clock);

        assertEquals(1, recovery.recoverExpiredRuns());
        verify(leases).renew(firstLease, clock.instant());
        verify(runner).execute(snapshot, secondLease);
    }

    @Test
    void pausedAttemptWithoutOpenPauseRequiresManualReview() {
        WorkflowRunEntity run = run(8L);
        WorkflowLease lease = new WorkflowLease(8L, 99L, "recovery-8", 2,
                Instant.parse("2026-12-02T00:00:10Z"));
        WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
        attempt.setNodeName("approve");
        attempt.setAttemptNo(1);
        Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), java.time.ZoneOffset.UTC);
        when(runs.selectExpiredRunning(any(), anyInt())).thenReturn(List.of(run));
        when(leases.acquire(eq(run), anyString(), any())).thenReturn(lease);
        when(attempts.selectCount(any())).thenReturn(0L);
        when(attempts.selectList(any())).thenReturn(List.of(attempt));
        when(steps.selectList(any())).thenReturn(List.of());
        when(runner.failForManualReview(lease)).thenReturn(new WorkflowRunResult(8L, "failed", null, "review"));
        DagRecoveryService recovery = new DagRecoveryService(runner, runs, leases, attempts, steps, pauses,
                snapshots, payloads, new ObjectMapper(), 50, clock);

        assertEquals(1, recovery.recoverExpiredRuns());
        verify(runner).failForManualReview(lease);
        verifyNoInteractions(snapshots, payloads);
    }

    private static WorkflowRunEntity run(long id) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(id);
        run.setWorkspaceId(99L);
        run.setRuntimeVersion("dag-v2");
        run.setState("running");
        return run;
    }
}
