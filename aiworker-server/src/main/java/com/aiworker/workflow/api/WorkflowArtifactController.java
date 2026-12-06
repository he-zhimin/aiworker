package com.aiworker.workflow.api;

import com.aiworker.common.result.R;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.model.WorkflowRunArtifactEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.RunWorkspaceLayout;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/**
 * Read-only surface for workflow run artifacts: list the manifest rows and
 * stream a single artifact's bytes. Both endpoints resolve the run first so
 * a caller from another workspace can't enumerate or fetch content by
 * guessing ids; the download additionally re-hashes the file and refuses to
 * serve content that no longer matches its captured manifest.
 */
@Tag(name = "工作流产物")
@RestController
@RequestMapping("/api/v1/workflows/runs")
@RequiredArgsConstructor
public class WorkflowArtifactController {

    private final WorkflowRunMapper runMapper;
    private final RunArtifactService artifacts;
    private final RunWorkspaceService runWorkspace;

    @Operation(summary = "List artifact metadata captured for a run in the caller's workspace.")
    @GetMapping("/{runId}/artifacts")
    @RequireWorkspaceRole("viewer")
    public R<List<WorkflowRunArtifactEntity>> list(@PathVariable long runId,
                                                   @RequestHeader("X-Workspace-Id") long workspaceId) {
        if (!ownsRun(runId, workspaceId)) {
            return R.fail("run not found: " + runId);
        }
        return R.ok(artifacts.list(runId, workspaceId));
    }

    @Operation(summary = "Download a single artifact, verifying it against its manifest hash first.")
    @GetMapping("/{runId}/artifacts/{artifactId}/content")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<?> download(@PathVariable long runId,
                                      @PathVariable long artifactId,
                                      @RequestHeader("X-Workspace-Id") long workspaceId) {
        if (!ownsRun(runId, workspaceId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail("run not found: " + runId));
        }
        WorkflowRunArtifactEntity artifact = artifacts.get(artifactId, runId, workspaceId);
        if (artifact == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail("artifact not found: " + artifactId));
        }
        Path file;
        try {
            Path runDir = runWorkspace.resolveExisting(workspaceId, runId);
            file = RunWorkspaceLayout.resolveExistingFile(runDir, artifact.getRelativePath());
        } catch (IllegalArgumentException | IllegalStateException e) {
            // Workspace deleted, file removed, or path no longer safe — the
            // manifest row is stale, which is a not-found from the caller's
            // point of view.
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail("artifact content unavailable: " + artifact.getRelativePath()));
        }
        if (!artifacts.matchesManifest(file, artifact.getByteSize(), artifact.getSha256())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(R.fail("artifact_content_changed: " + artifact.getRelativePath()));
        }
        return ResponseEntity.ok()
                .contentType(validMediaType(artifact.getMediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition(artifact.getRelativePath()))
                .contentLength(artifact.getByteSize())
                .body((Resource) new FileSystemResource(file));
    }

    private boolean ownsRun(long runId, long workspaceId) {
        WorkflowRunEntity run = runMapper.selectById(runId);
        return run != null && run.getWorkspaceId() != null && run.getWorkspaceId() == workspaceId;
    }

    private static MediaType validMediaType(String raw) {
        if (raw == null || raw.isBlank() || raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(raw);
        } catch (RuntimeException e) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private static String disposition(String relativePath) {
        String name = Path.of(relativePath).getFileName().toString();
        return ContentDisposition.attachment()
                .filename(name, StandardCharsets.UTF_8)
                .build()
                .toString();
    }
}
