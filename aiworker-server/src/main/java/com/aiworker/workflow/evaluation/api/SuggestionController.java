package com.aiworker.workflow.evaluation.api;

import com.aiworker.common.result.R;
import com.aiworker.workflow.evaluation.SuggestionApplyService;
import com.aiworker.workflow.evaluation.model.RunSuggestionEntity;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.function.Supplier;

/**
 * Apply / roll back an evaluation suggestion. Graph suggestions publish a new
 * workflow revision; gate suggestions toggle the target agent's gate rows.
 */
@Tag(name = "运行建议")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SuggestionController {

    private final SuggestionApplyService suggestions;

    @Operation(summary = "Apply a suggestion to the workflow or its agent gates.")
    @PostMapping("/suggestions/{suggestionId}/apply")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> apply(@PathVariable long suggestionId,
                                   @RequestHeader("X-Workspace-Id") long workspaceId,
                                   @RequestParam(value = "userId", required = false) Long userId) {
        return handle(suggestionId, () -> suggestions.apply(workspaceId, suggestionId, userId));
    }

    @Operation(summary = "Roll back an applied suggestion, restoring its pre-image.")
    @PostMapping("/suggestions/{suggestionId}/rollback")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> rollback(@PathVariable long suggestionId,
                                      @RequestHeader("X-Workspace-Id") long workspaceId,
                                      @RequestParam(value = "userId", required = false) Long userId) {
        return handle(suggestionId, () -> suggestions.rollback(workspaceId, suggestionId, userId));
    }

    private ResponseEntity<?> handle(long suggestionId, Supplier<RunSuggestionEntity> action) {
        try {
            return ResponseEntity.ok(R.ok(action.get()));
        } catch (IllegalArgumentException e) {
            // The envelope code drives the wire status (RHttpStatusAdvice), so
            // the status must be repeated inside R.fail(int, String).
            boolean missing = e.getMessage() != null && e.getMessage().contains("not found");
            int code = missing ? 404 : 400;
            return ResponseEntity.status(missing ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST)
                    .body(R.fail(code, e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(R.fail(409, e.getMessage()));
        }
    }
}
