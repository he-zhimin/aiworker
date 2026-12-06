package com.aiworker.workflow.runtime;

import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.service.RunnerTaskService;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteWorkflowAdapterTest {

    private RunnerTaskService tasks;
    private WorkflowRunMapper runs;
    private WorkflowRunContext context;
    private DagExecution execution;
    private WorkflowStep step;

    @BeforeEach
    void setUp() {
        tasks = mock(RunnerTaskService.class);
        runs = mock(WorkflowRunMapper.class);
        context = new WorkflowRunContext(7L, 3L, 11L, 12L, Map.of());
        execution = new DagExecution(mock(WorkflowLease.class), 1, 0, "dispatch-1", "build");
        step = new WorkflowStep("build", null, null, null,
                new StepMode.Remote("make build", 30), null, null, "out", "json", null, null, null, null,
                NodeKind.REMOTE, null);
    }

    @Test
    void failsWhenRemoteExecutionDisabled() {
        RemoteWorkflowAdapter adapter = adapter(false, 0, 600, Clock.systemUTC());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> adapter.execute(step, context, execution));
        assertTrue(e.getMessage().contains("aiworker.workflow.remote.enabled"));
    }

    @Test
    void submitsAndReturnsJsonOutputForSuccessfulTask() {
        RunnerTaskEntity queued = task(41L, RunnerTaskService.STATUS_QUEUED, null);
        RunnerTaskEntity done = task(41L, RunnerTaskService.STATUS_SUCCEEDED, 0);
        done.setRunnerId(9L);
        when(tasks.submit(context.workspaceId(), context.runId(), "build", 1, 0, 0L,
                "remote:7:build:1:0:0", "make build", 30)).thenReturn(queued);
        when(tasks.find(41L)).thenReturn(queued, done);

        StepResult result = adapter(true, 0, 600, Clock.systemUTC()).execute(step, context, execution);

        assertEquals(StepResult.State.SUCCEEDED, result.state());
        assertEquals("json", result.outputContentType());
        Map<?, ?> output = assertInstanceOf(Map.class, result.outputValue());
        assertEquals(41L, output.get("taskId"));
        assertEquals(0, output.get("exitCode"));
        verify(tasks, never()).cancel(anyLong(), anyString());
    }

    @Test
    void failsWithTaskDetailsWhenExitNonZero() {
        RunnerTaskEntity failed = task(41L, RunnerTaskService.STATUS_FAILED, 2);
        failed.setErrorMessage("make: *** [build] Error 2");
        when(tasks.submit(anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyLong(),
                anyString(), anyString(), anyInt())).thenReturn(task(41L, RunnerTaskService.STATUS_QUEUED, null));
        when(tasks.find(41L)).thenReturn(failed);

        StepResult result = adapter(true, 0, 600, Clock.systemUTC()).execute(step, context, execution);

        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("taskId=41"));
        assertTrue(result.errorMessage().contains("exitCode=2"));
        assertTrue(result.errorMessage().contains("Error 2"));
    }

    @Test
    void cancelsTaskWhenRunCancelRequested() {
        when(tasks.submit(anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyLong(),
                anyString(), anyString(), anyInt())).thenReturn(task(41L, RunnerTaskService.STATUS_QUEUED, null));
        when(tasks.find(41L)).thenReturn(task(41L, RunnerTaskService.STATUS_RUNNING, null));
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setCancelRequestedAt(Instant.parse("2026-12-03T00:00:00Z"));
        when(runs.selectById(7L)).thenReturn(run);

        StepResult result = adapter(true, 0, 600, Clock.systemUTC()).execute(step, context, execution);

        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("cancelled"));
        verify(tasks).cancel(eq(41L), anyString());
    }

    @Test
    void timesOutAndCancelsWhenDeadlinePassed() {
        when(tasks.submit(anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyLong(),
                anyString(), anyString(), anyInt())).thenReturn(task(41L, RunnerTaskService.STATUS_QUEUED, null));
        when(tasks.find(41L)).thenReturn(task(41L, RunnerTaskService.STATUS_CLAIMED, null));

        StepResult result = adapter(true, 0, 600, advancingClock()).execute(step, context, execution);

        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("timed out"));
        verify(tasks).cancel(eq(41L), anyString());
    }

    @Test
    void capsRequestedTimeoutAtConfiguredMaximum() {
        when(tasks.submit(anyLong(), anyLong(), anyString(), anyInt(), anyInt(), anyLong(),
                anyString(), anyString(), anyInt())).thenReturn(task(41L, RunnerTaskService.STATUS_QUEUED, null));
        when(tasks.find(41L)).thenReturn(task(41L, RunnerTaskService.STATUS_SUCCEEDED, 0));

        adapter(true, 0, 10, Clock.systemUTC()).execute(step, context, execution);

        verify(tasks).submit(context.workspaceId(), context.runId(), "build", 1, 0, 0L,
                "remote:7:build:1:0:0", "make build", 10);
    }

    private RemoteWorkflowAdapter adapter(boolean enabled, long pollMillis, int maxTimeout, Clock clock) {
        return new RemoteWorkflowAdapter(tasks, runs, enabled, pollMillis, maxTimeout, clock);
    }

    private static Clock advancingClock() {
        Instant start = Instant.parse("2026-12-03T00:00:00Z");
        return new Clock() {
            private int calls;

            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return start.plusSeconds(5L * calls++); }
        };
    }

    private static RunnerTaskEntity task(long id, String status, Integer exitCode) {        RunnerTaskEntity task = new RunnerTaskEntity();
        task.setId(id);
        task.setRunId(7L);
        task.setWorkspaceId(3L);
        task.setStatus(status);
        task.setExitCode(exitCode);
        task.setCancelRequested(0);
        return task;
    }
}
