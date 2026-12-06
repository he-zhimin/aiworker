package com.aiworker.runner.service;

import com.aiworker.runner.RunnerLeaseMismatchException;
import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.repository.RunnerTaskMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunnerTaskServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    @Mock RunnerTaskMapper tasks;

    private RunnerTaskService service() {
        return new RunnerTaskService(tasks, Clock.fixed(NOW, ZoneOffset.UTC), 60, 3);
    }

    @Test
    void submitReusesExistingDispatchKeyWithoutInserting() {
        RunnerTaskEntity existing = task(9L, RunnerTaskService.STATUS_QUEUED);
        when(tasks.selectOne(any())).thenReturn(existing);

        RunnerTaskEntity returned = service().submit(7, 11, "build", 1, 0, 3,
                "11:build:1:0:3", "npm test", 120);

        assertEquals(9L, returned.getId());
        verify(tasks, never()).insert(any(RunnerTaskEntity.class));
    }

    @Test
    void submitFallsBackToWinnerWhenDuplicateKeyRaceHappens() {
        RunnerTaskEntity winner = task(12L, RunnerTaskService.STATUS_QUEUED);
        when(tasks.selectOne(any())).thenReturn(null, winner);
        when(tasks.insert(any(RunnerTaskEntity.class))).thenThrow(new DuplicateKeyException("dup"));

        RunnerTaskEntity returned = service().submit(7, 11, "build", 1, 0, 3,
                "11:build:1:0:3", "npm test", 120);

        assertEquals(12L, returned.getId());
    }

    @Test
    void claimIssuesALeaseAndRetriesWhenTheRowWasStolen() {
        RunnerTaskEntity candidate = task(9L, RunnerTaskService.STATUS_QUEUED);
        when(tasks.selectNextQueued(7L)).thenReturn(candidate);
        when(tasks.claim(eq(9L), eq(5L), any(), any(), any())).thenReturn(0, 1);

        Optional<RunnerTaskEntity> claimed = service().claim(5L, 7L);

        assertTrue(claimed.isPresent());
        assertEquals(RunnerTaskService.STATUS_CLAIMED, claimed.get().getStatus());
        assertEquals(5L, claimed.get().getRunnerId());
        assertTrue(claimed.get().getLeaseId().startsWith("lease_"));
        assertEquals(NOW.plusSeconds(60), claimed.get().getLeaseExpiresAt());
        assertEquals(1, claimed.get().getAttempts());
        verify(tasks, org.mockito.Mockito.times(2)).claim(eq(9L), eq(5L), any(), any(), any());
    }

    @Test
    void claimReturnsEmptyWhenQueueIsEmpty() {
        when(tasks.selectNextQueued(7L)).thenReturn(null);

        assertTrue(service().claim(5L, 7L).isEmpty());
    }

    @Test
    void heartbeatOnAStaleLeaseIsRejectedWithIds() {
        when(tasks.extendLease(9L, 5L, "lease_old", NOW, NOW.plusSeconds(60))).thenReturn(0);

        RunnerLeaseMismatchException ex = assertThrows(RunnerLeaseMismatchException.class,
                () -> service().heartbeat(9L, 5L, "lease_old"));

        assertTrue(ex.getMessage().contains("taskId=9"), ex.getMessage());
        assertTrue(ex.getMessage().contains("runnerId=5"), ex.getMessage());
        assertTrue(ex.getMessage().contains("leaseId=lease_old"), ex.getMessage());
    }

    @Test
    void heartbeatReportsCancellationRequestedByTheServer() {
        when(tasks.extendLease(9L, 5L, "lease_x", NOW, NOW.plusSeconds(60))).thenReturn(1);
        RunnerTaskEntity task = task(9L, RunnerTaskService.STATUS_CLAIMED);
        task.setCancelRequested(1);
        when(tasks.selectById(9L)).thenReturn(task);

        var lease = service().heartbeat(9L, 5L, "lease_x");

        assertTrue(lease.cancelRequested());
        assertEquals(NOW.plusSeconds(60), lease.leaseExpiresAt());
    }

    @Test
    void staleResultNeverWritesToTheTask() {
        when(tasks.completeFenced(eq(9L), eq(5L), eq("lease_old"), any(), any(), any(), any(), any()))
                .thenReturn(0);

        RunnerLeaseMismatchException ex = assertThrows(RunnerLeaseMismatchException.class,
                () -> service().complete(9L, 5L, "lease_old", 0, null));

        assertTrue(ex.getMessage().contains("result"), ex.getMessage());
        assertTrue(ex.getMessage().contains("leaseId=lease_old"), ex.getMessage());
    }

    @Test
    void nonZeroExitCodeIsRecordedAsFailed() {
        when(tasks.completeFenced(eq(9L), eq(5L), eq("lease_x"), any(), any(), any(), any(), any()))
                .thenReturn(1);
        when(tasks.selectById(9L)).thenReturn(task(9L, RunnerTaskService.STATUS_FAILED));

        service().complete(9L, 5L, "lease_x", 2, "boom");

        ArgumentCaptor<String> status = ArgumentCaptor.forClass(String.class);
        verify(tasks).completeFenced(eq(9L), eq(5L), eq("lease_x"), status.capture(),
                eq(2), any(), eq("boom"), any());
        assertEquals(RunnerTaskService.STATUS_FAILED, status.getValue());
    }

    @Test
    void expirySweepRequeuesRetryableTasksAndTimesOutTheRest() {
        when(tasks.timeOutExpired(NOW)).thenReturn(2);
        when(tasks.requeueExpired(NOW)).thenReturn(4);

        var sweep = service().expireLeases();

        assertEquals(2, sweep.timedOut());
        assertEquals(4, sweep.requeued());
    }

    @Test
    void cancelQueuesReasonAndFlagsAnActiveTask() {
        when(tasks.cancelQueued(eq(9L), eq("user"), any())).thenReturn(0);
        when(tasks.requestCancel(eq(9L), any())).thenReturn(1);

        assertTrue(service().cancel(9L, "user"));
    }

    @Test
    void cancelRunReturnsFalseWhenNothingWasActive() {
        when(tasks.cancelQueuedForRun(eq(11L), any(), any())).thenReturn(0);
        when(tasks.requestCancelForRun(eq(11L), any())).thenReturn(0);

        assertFalse(service().cancelRun(11L, "user"));
    }

    private static RunnerTaskEntity task(long id, String status) {
        RunnerTaskEntity task = new RunnerTaskEntity();
        task.setId(id);
        task.setWorkspaceId(7L);
        task.setRunId(11L);
        task.setNodeName("build");
        task.setStatus(status);
        task.setAttempts(0);
        task.setCancelRequested(0);
        return task;
    }
}
