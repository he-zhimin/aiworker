package com.aiworker.workflow.api;

import com.aiworker.common.result.R;
import com.aiworker.runner.service.RunnerTaskService;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;

/**
 * Requests cancellation of a workflow run. Running runs get a cancel flag the
 * DAG loop observes at the top of each batch; pending/paused runs have no
 * executor to observe it, so they are transitioned directly.
 */
@Tag(name = "工作流运行控制")
@RestController
@RequestMapping("/api/v1/workflows/runs")
@RequiredArgsConstructor
public class RunCancelController {

    private static final Set<String> TERMINAL = Set.of("succeeded", "failed", "cancelled", "timed_out");

    private final WorkflowRunMapper runs;
    private final RunnerTaskService runnerTasks;

    @Operation(summary = "Cancel a pending, paused or running workflow run.")
    @PostMapping("/{runId}/cancel")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> cancel(@PathVariable long runId,
                                    @RequestHeader("X-Workspace-Id") long workspaceId) {
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null || run.getWorkspaceId() != workspaceId) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail(404, "run not found: runId=" + runId + ", workspaceId=" + workspaceId));
        }
        String state = run.getState();
        if (TERMINAL.contains(state)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(R.fail(409, "run is already terminal: runId=" + runId + ", state=" + state));
        }
        Instant now = Instant.now();
        LocalDateTime completedAt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        String reason = "cancelled by operator: runId=" + runId;
        if ("running".equals(state)) {
            int updated = runs.requestCancel(runId, workspaceId, now);
            if (updated == 0) {
                WorkflowRunEntity latest = runs.selectById(runId);
                if (latest == null || latest.getCancelRequestedAt() == null) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(R.fail(409, "run state changed before cancel: runId=" + runId
                                    + ", state=" + (latest == null ? "<missing>" : latest.getState())));
                }
            }
            runnerTasks.cancelRun(runId, reason);
            return ResponseEntity.ok(R.ok(Map.of("runId", runId, "state", "cancelling")));
        }
        int updated = runs.cancelPendingOrPaused(runId, workspaceId, reason, completedAt);
        if (updated == 0) {
            WorkflowRunEntity latest = runs.selectById(runId);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(R.fail(409, "run state changed before cancel: runId=" + runId
                            + ", state=" + (latest == null ? "<missing>" : latest.getState())));
        }
        runnerTasks.cancelRun(runId, reason);
        return ResponseEntity.ok(R.ok(Map.of("runId", runId, "state", "cancelled")));
    }
}
