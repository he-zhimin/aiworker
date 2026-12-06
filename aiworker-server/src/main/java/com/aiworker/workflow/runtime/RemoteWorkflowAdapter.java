package com.aiworker.workflow.runtime;

import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.service.RunnerTaskService;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Hands a remote node's command to the outbound runner queue and waits for
 * the runner to report back. The DAG thread stays in the loop (polling the
 * task row) so the existing lease heartbeat keeps proving liveness; the
 * actual command runs outside the server process.
 */
@Component
public class RemoteWorkflowAdapter implements DagNodeAdapter {

    private final RunnerTaskService tasks;
    private final WorkflowRunMapper runs;
    private final boolean enabled;
    private final long pollIntervalMs;
    private final int maxTimeoutSeconds;
    private final Clock clock;

    @Autowired
    public RemoteWorkflowAdapter(RunnerTaskService tasks, WorkflowRunMapper runs,
                                 @Value("${aiworker.workflow.remote.enabled:false}") boolean enabled,
                                 @Value("${aiworker.workflow.remote.poll-interval-ms:1000}") long pollIntervalMs,
                                 @Value("${aiworker.workflow.remote.max-timeout-seconds:600}")
                                 int maxTimeoutSeconds) {
        this(tasks, runs, enabled, pollIntervalMs, maxTimeoutSeconds, Clock.systemUTC());
    }

    RemoteWorkflowAdapter(RunnerTaskService tasks, WorkflowRunMapper runs,
                          boolean enabled, long pollIntervalMs, int maxTimeoutSeconds, Clock clock) {
        this.tasks = tasks;
        this.runs = runs;
        this.enabled = enabled;
        this.pollIntervalMs = pollIntervalMs;
        this.maxTimeoutSeconds = maxTimeoutSeconds;
        this.clock = clock;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.REMOTE;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        if (!enabled) {
            throw new IllegalStateException("remote node " + step.name()
                    + " requires remote runners; set aiworker.workflow.remote.enabled=true to enable");
        }
        if (maxTimeoutSeconds <= 0) {
            throw new IllegalStateException("remote max timeout must be positive: " + maxTimeoutSeconds);
        }
        StepMode.Remote remote = (StepMode.Remote) step.mode();
        int requested = firstPositive(remote.timeoutSecs(), step.timeoutSecs(), 120);
        int timeout = Math.min(requested, maxTimeoutSeconds);
        long generation = execution.lease().generation();
        String dispatchKey = "remote:" + context.runId() + ":" + step.name() + ":"
                + execution.attemptNo() + ":" + execution.reworkNo() + ":" + generation;
        RunnerTaskEntity submitted = tasks.submit(context.workspaceId(), context.runId(), step.name(),
                (int) execution.attemptNo(), (int) execution.reworkNo(), generation, dispatchKey,
                remote.command(), timeout);
        long taskId = submitted.getId();
        Instant deadline = clock.instant().plusSeconds(timeout);
        while (true) {
            RunnerTaskEntity current = tasks.find(taskId);
            if (current == null) {
                return StepResult.failed("remote task disappeared: taskId=" + taskId
                        + ", runId=" + context.runId());
            }
            String status = current.getStatus();
            if (RunnerTaskService.STATUS_SUCCEEDED.equals(status)) {
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("taskId", current.getId());
                output.put("exitCode", current.getExitCode());
                output.put("runnerId", current.getRunnerId());
                return StepResult.succeeded(null, "json", output,
                        "remote completed: taskId=" + taskId + ", exitCode=" + current.getExitCode());
            }
            if (isTerminal(status)) {
                return StepResult.failed("remote task " + status + ": taskId=" + taskId
                        + ", runId=" + context.runId() + ", exitCode=" + current.getExitCode()
                        + ", error=" + current.getErrorMessage());
            }
            if (cancelRequested(context.runId(), current)) {
                tasks.cancel(taskId, "run cancel requested: runId=" + context.runId());
                return StepResult.failed("remote task cancelled: taskId=" + taskId
                        + ", runId=" + context.runId());
            }
            if (!clock.instant().isBefore(deadline)) {
                tasks.cancel(taskId, "remote task timed out after " + timeout + "s");
                return StepResult.failed("remote task timed out after " + timeout + "s: taskId=" + taskId
                        + ", runId=" + context.runId());
            }
            try {
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                tasks.cancel(taskId, "interrupted while waiting: runId=" + context.runId());
                throw new IllegalStateException("remote task interrupted: taskId=" + taskId
                        + ", runId=" + context.runId(), e);
            }
        }
    }

    private boolean cancelRequested(long runId, RunnerTaskEntity task) {
        if (task.getCancelRequested() != null && task.getCancelRequested() != 0) return true;
        WorkflowRunEntity run = runs.selectById(runId);
        return run != null && run.getCancelRequestedAt() != null;
    }

    private static boolean isTerminal(String status) {
        return RunnerTaskService.STATUS_FAILED.equals(status)
                || RunnerTaskService.STATUS_CANCELLED.equals(status)
                || RunnerTaskService.STATUS_TIMED_OUT.equals(status);
    }

    private static int firstPositive(Integer... values) {
        for (Integer value : values) {
            if (value != null && value > 0) return value;
        }
        return 120;
    }
}
