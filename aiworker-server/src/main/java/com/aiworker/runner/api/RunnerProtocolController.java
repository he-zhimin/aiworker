package com.aiworker.runner.api;

import com.aiworker.common.result.R;
import com.aiworker.runner.RunnerLeaseMismatchException;
import com.aiworker.runner.RunnerProtocolMismatchException;
import com.aiworker.runner.RunnerProtocolVersion;
import com.aiworker.runner.RunnerWorkspaceArchive;
import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.service.RunnerRegistryService;
import com.aiworker.runner.service.RunnerTaskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Optional;

/**
 * Wire protocol used by outbound runners. Authenticated by the one-time token
 * issued at registration ({@code X-Runner-Token}); these paths are excluded
 * from JWT auth so the token is the sole gatekeeper.
 */
@Tag(name = "Runner 协议")
@RestController
@RequestMapping("/api/v1/runners/protocol")
@RequiredArgsConstructor
public class RunnerProtocolController {

    private final RunnerRegistryService registry;
    private final RunnerTaskService tasks;
    private final RunnerWorkspaceArchive archives;

    @Value("${aiworker.version:dev}")
    private String serverVersion;

    public record HeartbeatBody(String version, Integer protocolVersion) {
    }

    public record LeaseBody(String leaseId) {
    }

    public record ResultBody(String leaseId, Integer exitCode, String errorMessage) {
    }

    public record ClaimedTask(long taskId, long runId, String nodeName, int attemptNo, int reworkNo,
                              String command, int timeoutSeconds, String leaseId, Instant leaseExpiresAt) {
    }

    @Operation(summary = "Runner heartbeat; returns negotiated protocol and lease duration.")
    @PostMapping("/heartbeat")
    public ResponseEntity<?> heartbeat(@RequestHeader("X-Runner-Token") String token,
                                       @RequestBody(required = false) HeartbeatBody body) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        try {
            Integer protocol = body == null || body.protocolVersion() == null
                    ? runner.getProtocolVersion() : body.protocolVersion();
            boolean active = registry.heartbeat(runner.getId(),
                    body == null ? null : body.version(), protocol);
            if (!active) return unauthorized();
            return ResponseEntity.ok(R.ok(new HeartbeatResult(serverVersion, RunnerProtocolVersion.CURRENT,
                    registry.leaseSeconds(), runner.getId())));
        } catch (RunnerProtocolMismatchException e) {
            return conflict(e.getMessage());
        }
    }

    @Operation(summary = "Claim the oldest queued task, or 204 when the queue is empty.")
    @PostMapping("/claim")
    public ResponseEntity<?> claim(@RequestHeader("X-Runner-Token") String token) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        Optional<RunnerTaskEntity> claimed = tasks.claim(runner.getId(), runner.getWorkspaceId());
        if (claimed.isEmpty()) {
            return ResponseEntity.noContent().build();
        }
        RunnerTaskEntity task = claimed.get();
        return ResponseEntity.ok(R.ok(new ClaimedTask(task.getId(), task.getRunId(), task.getNodeName(),
                task.getAttemptNo(), task.getReworkNo(), task.getCommandText(), task.getTimeoutSeconds(),
                task.getLeaseId(), task.getLeaseExpiresAt())));
    }

    @Operation(summary = "Extend the task lease; the response carries a cancel flag.")
    @PostMapping("/tasks/{taskId}/heartbeat")
    public ResponseEntity<?> taskHeartbeat(@RequestHeader("X-Runner-Token") String token,
                                           @PathVariable long taskId,
                                           @RequestBody LeaseBody body) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        RunnerTaskEntity task = owned(taskId, runner.getId());
        if (task == null) return taskNotFound(taskId, runner.getId());
        try {
            var lease = tasks.heartbeat(taskId, runner.getId(), body.leaseId());
            return ResponseEntity.ok(R.ok(lease));
        } catch (RunnerLeaseMismatchException e) {
            return conflict(e.getMessage());
        }
    }

    @Operation(summary = "Report a terminal result for a claimed task.")
    @PostMapping("/tasks/{taskId}/result")
    public ResponseEntity<?> result(@RequestHeader("X-Runner-Token") String token,
                                    @PathVariable long taskId,
                                    @RequestBody ResultBody body) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        RunnerTaskEntity task = owned(taskId, runner.getId());
        if (task == null) return taskNotFound(taskId, runner.getId());
        try {
            RunnerTaskEntity completed = tasks.complete(taskId, runner.getId(), body.leaseId(),
                    body.exitCode(), body.errorMessage());
            return ResponseEntity.ok(R.ok(new ResultView(completed.getId(), completed.getStatus(),
                    completed.getExitCode())));
        } catch (RunnerLeaseMismatchException e) {
            return conflict(e.getMessage());
        }
    }

    @Operation(summary = "Download the run workspace zip for the claimed task.")
    @GetMapping("/tasks/{taskId}/workspace")
    public ResponseEntity<?> downloadWorkspace(@RequestHeader("X-Runner-Token") String token,
                                               @PathVariable long taskId) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        RunnerTaskEntity task = owned(taskId, runner.getId());
        if (task == null) return taskNotFound(taskId, runner.getId());
        byte[] zip = archives.export(task.getWorkspaceId(), task.getRunId());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=run-" + task.getRunId() + ".zip")
                .body(zip);
    }

    @Operation(summary = "Upload the workspace zip produced by the runner.")
    @PostMapping("/tasks/{taskId}/workspace")
    public ResponseEntity<?> uploadWorkspace(@RequestHeader("X-Runner-Token") String token,
                                             @PathVariable long taskId,
                                             @RequestBody byte[] archive) {
        WorkflowRunnerEntity runner = authenticated(token);
        if (runner == null) return unauthorized();
        RunnerTaskEntity task = owned(taskId, runner.getId());
        if (task == null) return taskNotFound(taskId, runner.getId());
        try {
            archives.importArchive(task.getWorkspaceId(), task.getRunId(),
                    new java.io.ByteArrayInputStream(archive));
            return ResponseEntity.ok(R.ok(new UploadView(taskId, archive.length)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(R.fail(400, e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(500).body(R.fail(500, e.getMessage()));
        }
    }

    private WorkflowRunnerEntity authenticated(String token) {
        return registry.authenticate(token).orElse(null);
    }

    private RunnerTaskEntity owned(long taskId, long runnerId) {
        RunnerTaskEntity task = tasks.find(taskId);
        if (task == null || task.getRunnerId() == null || task.getRunnerId() != runnerId) {
            return null;
        }
        return task;
    }

    private static ResponseEntity<?> unauthorized() {
        return ResponseEntity.status(401).body(R.fail(401, "runner token missing, invalid or disabled"));
    }

    private static ResponseEntity<?> conflict(String message) {
        return ResponseEntity.status(409).body(R.fail(409, message));
    }

    private static ResponseEntity<?> taskNotFound(long taskId, long runnerId) {
        return ResponseEntity.status(404).body(R.fail(404,
                "runner task not found: taskId=" + taskId + ", runnerId=" + runnerId));
    }

    public record HeartbeatResult(String serverVersion, int protocolVersion, long leaseSeconds, long runnerId) {
    }

    public record ResultView(long taskId, String status, Integer exitCode) {
    }

    public record UploadView(long taskId, int bytes) {
    }
}
