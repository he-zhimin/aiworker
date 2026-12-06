package com.aiworker.workflow.api;

import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.repository.RunCheckpointMapper;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.DagRunSnapshot;
import com.aiworker.workflow.runtime.DagRunSnapshotService;
import com.aiworker.workflow.runtime.PayloadStore;
import com.aiworker.workflow.runtime.RunCheckpointEntity;
import com.aiworker.workflow.runtime.RunCheckpointService;
import com.aiworker.workflow.runtime.RunWorkspaceLayout;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workflow.runtime.WorkflowEvent;
import com.aiworker.workflow.runtime.WorkflowEventService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only run workbench aggregation: snapshot graph, incremental events,
 * attempts, checkpoints, workspace files, SCM snapshot, plus the admin-only
 * sandbox terminal. Every endpoint resolves the run against the caller's
 * {@code X-Workspace-Id} first, so cross-workspace ids are indistinguishable
 * from missing ones.
 */
@Tag(name = "运行工作台")
@RestController
@RequestMapping("/api/v1/workflows/runs")
@RequiredArgsConstructor
public class RunWorkbenchController {

    private static final int MAX_EVENT_LIMIT = 500;
    private static final int MAX_LISTED_FILES = 1000;
    private static final long MAX_TEXT_BYTES = 256L * 1024L;

    private final WorkflowRunMapper runs;
    private final WorkflowRevisionMapper revisions;
    private final WorkflowEventService events;
    private final WorkflowDagAttemptMapper attempts;
    private final RunCheckpointMapper checkpoints;
    private final RunCheckpointService checkpointService;
    private final RunWorkspaceService runWorkspace;
    private final DagRunSnapshotService snapshots;
    private final PayloadStore payloads;
    private final ObjectMapper mapper;
    private final RunScmService scm;
    private final RunTerminalService terminal;

    @Operation(summary = "Immutable DAG snapshot captured at run start")
    @GetMapping("/{runId}/graph")
    @RequireWorkspaceRole("viewer")
    public R<JsonNode> graph(@PathVariable long runId,
                             @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        WorkflowRunEntity run = requireRun(runId, ws);
        if (!DagRunSnapshotService.RUNTIME_VERSION.equals(run.getRuntimeVersion())) {
            return graphFromRevision(run);
        }
        DagRunSnapshot snapshot;
        try {
            snapshot = snapshots.load(run, payloads, mapper);
        } catch (RuntimeException e) {
            throw new aiworkerException(404, "graph snapshot unavailable: runId=" + runId
                    + ", workspaceId=" + ws + ", reason=" + e.getMessage());
        }
        try {
            return R.ok(mapper.readTree(snapshot.graphJson()));
        } catch (IOException e) {
            throw new aiworkerException(500, "graph snapshot is not valid JSON: runId=" + runId
                    + ", reason=" + e.getMessage());
        }
    }

    private R<JsonNode> graphFromRevision(WorkflowRunEntity run) {
        WorkflowRevisionEntity revision = run.getRevisionId() == null ? null : revisions.selectOne(
                new LambdaQueryWrapper<WorkflowRevisionEntity>()
                        .eq(WorkflowRevisionEntity::getId, run.getRevisionId())
                        .eq(WorkflowRevisionEntity::getWorkflowId, run.getWorkflowId()));
        if (revision == null || revision.getGraphJson() == null || revision.getGraphJson().isBlank()) {
            throw new aiworkerException(404, "workflow revision graph unavailable: runId=" + run.getId()
                    + ", workspaceId=" + run.getWorkspaceId() + ", revisionId=" + run.getRevisionId());
        }
        try {
            return R.ok(mapper.readTree(revision.getGraphJson()));
        } catch (IOException e) {
            throw new aiworkerException(500, "workflow revision graph is not valid JSON: runId=" + run.getId()
                    + ", reason=" + e.getMessage());
        }
    }

    @Operation(summary = "Incremental run events after a sequence number")
    @GetMapping("/{runId}/events")
    @RequireWorkspaceRole("viewer")
    public R<List<WorkflowEvent>> events(@PathVariable long runId,
                                         @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                         @RequestParam(value = "afterSeq", defaultValue = "0") long afterSeq,
                                         @RequestParam(value = "limit", defaultValue = "200") int limit) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        int effective = Math.min(Math.max(limit, 1), MAX_EVENT_LIMIT);
        return R.ok(events.list(runId, ws).stream()
                .filter(event -> event.eventSeq() > afterSeq)
                .limit(effective)
                .toList());
    }

    @Operation(summary = "Every dispatch attempt recorded for the run")
    @GetMapping("/{runId}/attempts")
    @RequireWorkspaceRole("viewer")
    public R<List<WorkflowDagAttemptEntity>> attempts(@PathVariable long runId,
                                                      @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        return R.ok(attempts.selectList(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, runId)
                .eq(WorkflowDagAttemptEntity::getWorkspaceId, ws)
                .orderByAsc(WorkflowDagAttemptEntity::getAttemptNo)
                .orderByAsc(WorkflowDagAttemptEntity::getReworkNo)));
    }

    @Operation(summary = "Checkpoints captured for the run")
    @GetMapping("/{runId}/checkpoints")
    @RequireWorkspaceRole("viewer")
    public R<List<RunCheckpointEntity>> checkpoints(@PathVariable long runId,
                                                    @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        return R.ok(checkpoints.selectList(new LambdaQueryWrapper<RunCheckpointEntity>()
                .eq(RunCheckpointEntity::getRunId, runId)
                .eq(RunCheckpointEntity::getWorkspaceId, ws)
                .orderByDesc(RunCheckpointEntity::getCreateTime)));
    }

    public record CheckpointRequest(String label) {
    }

    @Operation(summary = "Capture a checkpoint of the current run workspace")
    @PostMapping("/{runId}/checkpoints")
    @RequireWorkspaceRole("admin")
    public R<RunCheckpointEntity> createCheckpoint(@PathVariable long runId,
                                                   @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                                   @RequestBody(required = false) CheckpointRequest request) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        try {
            return R.ok(checkpointService.create(runId, ws, request == null ? null : request.label()));
        } catch (RuntimeException e) {
            throw new aiworkerException(409, "checkpoint failed: runId=" + runId
                    + ", workspaceId=" + ws + ", reason=" + e.getMessage());
        }
    }

    @Operation(summary = "Restore the run workspace from a checkpoint")
    @PostMapping("/{runId}/checkpoints/{checkpointId}/restore")
    @RequireWorkspaceRole("admin")
    public R<Map<String, Object>> restoreCheckpoint(@PathVariable long runId,
                                                    @PathVariable long checkpointId,
                                                    @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        try {
            Path restored = checkpointService.restore(runId, ws, checkpointId);
            return R.ok(Map.of("runId", runId, "checkpointId", checkpointId, "restored", true,
                    "path", restored == null ? "" : restored.toString()));
        } catch (RuntimeException e) {
            throw new aiworkerException(409, "checkpoint restore failed: runId=" + runId
                    + ", checkpointId=" + checkpointId + ", workspaceId=" + ws + ", reason=" + e.getMessage());
        }
    }

    @Operation(summary = "List a directory inside the run workspace")
    @GetMapping("/{runId}/files")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> files(@PathVariable long runId,
                                        @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                        @RequestParam(value = "path", required = false) String path) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        Path runDir = runDir(runId, ws);
        Path dir = resolveDirectory(runDir, path);
        List<Map<String, Object>> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path child : stream) {
                if (entries.size() >= MAX_LISTED_FILES) break;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", child.getFileName().toString());
                entry.put("type", Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS) ? "dir" : "file");
                entry.put("size", Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)
                        ? Files.size(child) : 0L);
                entries.add(entry);
            }
        } catch (IOException e) {
            throw new aiworkerException(500, "cannot list run files: runId=" + runId
                    + ", path=" + path + ", reason=" + e.getMessage());
        }
        entries.sort(Comparator.comparing(entry -> String.valueOf(entry.get("name"))));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("path", path == null ? "" : path);
        payload.put("entries", entries);
        return R.ok(payload);
    }

    @Operation(summary = "Read a UTF-8 text file from the run workspace (max 256KB)")
    @GetMapping("/{runId}/files/content")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<?> fileContent(@PathVariable long runId,
                                         @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                         @RequestParam("path") String path) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        Path runDir = runDir(runId, ws);
        Path file = resolveFile(runDir, path);
        try {
            long size = Files.size(file);
            if (size > MAX_TEXT_BYTES) {
                return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                        .body(R.fail(413, "file too large: path=" + path + ", bytes=" + size
                                + ", max=" + MAX_TEXT_BYTES));
            }
            byte[] bytes = Files.readAllBytes(file);
            if (looksBinary(bytes)) {
                return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                        .body(R.fail(415, "binary file cannot be previewed as text: path=" + path
                                + ", bytes=" + size));
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("path", path);
            payload.put("bytes", size);
            payload.put("content", new String(bytes, StandardCharsets.UTF_8));
            return ResponseEntity.ok(R.ok(payload));
        } catch (IOException e) {
            throw new aiworkerException(500, "cannot read run file: runId=" + runId
                    + ", path=" + path + ", reason=" + e.getMessage());
        }
    }

    @Operation(summary = "Git status/diff/log for each repository in the run workspace")
    @GetMapping("/{runId}/scm")
    @RequireWorkspaceRole("viewer")
    public R<RunScmService.ScmSnapshot> scm(@PathVariable long runId,
                                            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        return R.ok(scm.inspect(runDir(runId, ws)));
    }

    public record TerminalRequest(String command, Integer timeoutSecs) {
    }

    @Operation(summary = "Execute a command in the run workspace inside the Docker sandbox")
    @PostMapping("/{runId}/terminal")
    @RequireWorkspaceRole("admin")
    public R<RunTerminalService.TerminalResult> terminal(@PathVariable long runId,
                                                         @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                                         @RequestBody TerminalRequest request) {
        long ws = workspace(workspaceId);
        requireRun(runId, ws);
        if (request == null) {
            throw new aiworkerException(400, "terminal request body is required: runId=" + runId
                    + ", workspaceId=" + ws);
        }
        try {
            return R.ok(terminal.execute(runId, ws, runDir(runId, ws), request.command(), request.timeoutSecs()));
        } catch (IllegalArgumentException e) {
            throw new aiworkerException(400, e.getMessage());
        } catch (IllegalStateException e) {
            throw new aiworkerException(409, e.getMessage());
        }
    }

    private WorkflowRunEntity requireRun(long runId, long workspaceId) {
        WorkflowRunEntity run = runs.selectOne(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getId, runId)
                .eq(WorkflowRunEntity::getWorkspaceId, workspaceId));
        if (run == null) {
            throw new aiworkerException(404, "run not found: runId=" + runId + ", workspaceId=" + workspaceId);
        }
        return run;
    }

    private Path runDir(long runId, long workspaceId) {
        try {
            return runWorkspace.resolveExisting(workspaceId, runId);
        } catch (RuntimeException e) {
            throw new aiworkerException(404, "run workspace unavailable: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", reason=" + e.getMessage());
        }
    }

    private Path resolveDirectory(Path runDir, String path) {
        if (path == null || path.isBlank()) {
            return runDir;
        }
        Path candidate;
        try {
            candidate = RunWorkspaceLayout.resolveContained(runDir, path);
        } catch (IllegalArgumentException e) {
            throw new aiworkerException(400, "invalid path: path=" + path + ", reason=" + e.getMessage());
        }
        if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new aiworkerException(404, "directory not found: path=" + path);
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.startsWith(runDir.toRealPath())) {
                throw new aiworkerException(400, "invalid path: path=" + path + ", reason=path_escape");
            }
            return real;
        } catch (IOException e) {
            throw new aiworkerException(404, "directory not readable: path=" + path);
        }
    }

    private Path resolveFile(Path runDir, String path) {
        if (path == null || path.isBlank()) {
            throw new aiworkerException(400, "file path is required");
        }
        try {
            return RunWorkspaceLayout.resolveExistingFile(runDir, path);
        } catch (IllegalArgumentException e) {
            String reason = String.valueOf(e.getMessage());
            int status = reason.startsWith("path_missing") || reason.startsWith("path_not_file") ? 404 : 400;
            throw new aiworkerException(status, "invalid file path: path=" + path + ", reason=" + reason);
        }
    }

    private static boolean looksBinary(byte[] bytes) {
        int probe = Math.min(bytes.length, 8192);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    private static long workspace(Long workspaceId) {
        return workspaceId == null ? WorkspaceDefaults.id() : workspaceId;
    }
}
