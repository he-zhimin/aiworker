package com.aiworker.workflow.api;

import com.aiworker.common.result.R;
import com.aiworker.workflow.runtime.RunPreviewService;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Serves the newest static preview published for a run, scoped to the
 * caller's workspace. The response is always marked {@code nosniff} and never
 * lists directories or follows links: the preview service rejects absolute
 * and traversal paths, and expired previews return 410 after their directory
 * and row are removed.
 */
@Tag(name = "工作流预览")
@RestController
@RequestMapping("/api/v1/workflows/runs")
@RequiredArgsConstructor
public class WorkflowPreviewController {

    private final RunPreviewService previews;

    @Operation(summary = "Serve a published static preview file for a run.")
    @GetMapping("/{runId}/preview/{*path}")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> get(@PathVariable long runId,
                                 @PathVariable(required = false) String path,
                                 @RequestHeader("X-Workspace-Id") long workspaceId) {
        Path file;
        try {
            file = previews.resolve(runId, workspaceId, path);
        } catch (RunPreviewService.PreviewGoneException e) {
            return ResponseEntity.status(HttpStatus.GONE).body(R.fail(e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(R.fail(e.getMessage()));
        }
        try {
            return ResponseEntity.ok()
                    .contentType(mediaType(file))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                            .filename(file.getFileName().toString(), StandardCharsets.UTF_8)
                            .build().toString())
                    .contentLength(Files.size(file))
                    .body((Resource) new FileSystemResource(file));
        } catch (java.io.IOException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail("preview file unreadable: " + file.getFileName()));
        }
    }

    private static MediaType mediaType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".html") || name.endsWith(".htm")) return MediaType.TEXT_HTML;
        if (name.endsWith(".css")) return MediaType.valueOf("text/css");
        if (name.endsWith(".js") || name.endsWith(".mjs")) return MediaType.valueOf("text/javascript");
        if (name.endsWith(".json")) return MediaType.APPLICATION_JSON;
        if (name.endsWith(".svg")) return MediaType.valueOf("image/svg+xml");
        if (name.endsWith(".png")) return MediaType.IMAGE_PNG;
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return MediaType.IMAGE_JPEG;
        if (name.endsWith(".gif")) return MediaType.IMAGE_GIF;
        if (name.endsWith(".webp")) return MediaType.valueOf("image/webp");
        if (name.endsWith(".txt")) return MediaType.TEXT_PLAIN;
        return MediaType.APPLICATION_OCTET_STREAM;
    }
}
