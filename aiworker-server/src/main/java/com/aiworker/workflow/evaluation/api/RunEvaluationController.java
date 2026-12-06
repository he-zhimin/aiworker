package com.aiworker.workflow.evaluation.api;

import com.aiworker.common.result.R;
import com.aiworker.workflow.evaluation.RunEvaluationService;
import com.aiworker.workflow.evaluation.model.RunEvaluationEntity;
import com.aiworker.workflow.evaluation.model.RunSuggestionEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Run evaluation surface. Evaluation rows are immutable snapshots; calling
 * evaluate again appends a new snapshot with fresh suggestions.
 */
@Tag(name = "运行评估")
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RunEvaluationController {

    private final RunEvaluationService evaluations;
    private final WorkflowRunMapper runMapper;

    @Operation(summary = "Evaluate one run and store the metrics plus suggestions.")
    @PostMapping("/workflows/runs/{runId}/evaluate")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> evaluate(@PathVariable long runId,
                                      @RequestHeader("X-Workspace-Id") long workspaceId,
                                      @RequestParam(value = "userId", required = false) Long userId) {
        if (!ownsRun(workspaceId, runId)) {
            return notFound(runId);
        }
        try {
            return ResponseEntity.ok(R.ok(evaluations.evaluate(workspaceId, runId, userId)));
        } catch (IllegalArgumentException e) {
            // R.fail(String) carries code 500; RHttpStatusAdvice derives the
            // HTTP status from that code, so the explicit 400 must be in the
            // envelope or the client would see a 500.
            return ResponseEntity.badRequest().body(R.fail(400, e.getMessage()));
        }
    }

    @Operation(summary = "Latest evaluation for a run, with its suggestions.")
    @GetMapping("/workflows/runs/{runId}/evaluation")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<?> latest(@PathVariable long runId,
                                    @RequestHeader("X-Workspace-Id") long workspaceId) {
        if (!ownsRun(workspaceId, runId)) {
            return notFound(runId);
        }
        RunEvaluationEntity evaluation = evaluations.latest(workspaceId, runId);
        if (evaluation == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail(404, "evaluation not found for run: " + runId));
        }
        List<RunSuggestionEntity> suggestions = evaluations.suggestions(evaluation.getId());
        return ResponseEntity.ok(R.ok(new EvaluationView(evaluation, suggestions)));
    }

    @Operation(summary = "One evaluation snapshot with its suggestions.")
    @GetMapping("/evaluations/{evaluationId}")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> get(@PathVariable long evaluationId,
                                 @RequestHeader("X-Workspace-Id") long workspaceId) {
        RunEvaluationEntity evaluation = evaluations.get(workspaceId, evaluationId);
        if (evaluation == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(R.fail(404, "evaluation not found: " + evaluationId));
        }
        return ResponseEntity.ok(R.ok(new EvaluationView(evaluation,
                evaluations.suggestions(evaluationId))));
    }

    private boolean ownsRun(long workspaceId, long runId) {
        WorkflowRunEntity run = runMapper.selectById(runId);
        return run != null && run.getWorkspaceId() != null && run.getWorkspaceId() == workspaceId;
    }

    private static ResponseEntity<?> notFound(long runId) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(404, "run not found: " + runId));
    }

    public record EvaluationView(RunEvaluationEntity evaluation, List<RunSuggestionEntity> suggestions) {
    }
}
