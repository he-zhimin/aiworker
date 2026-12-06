package com.aiworker.cost.api;

import com.aiworker.common.result.R;
import com.aiworker.cost.CostReport;
import com.aiworker.cost.CostReportQuery;
import com.aiworker.cost.CostReportService;
import com.aiworker.cost.RunCostService;
import com.aiworker.cost.model.RunCostEntity;
import com.aiworker.cost.repository.RunCostMapper;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Cost reports and per-run cost inspection. Run ids outside the header
 * workspace answer as not found so tenants cannot probe foreign runs.
 */
@Tag(name = "成本报表")
@RestController
@RequestMapping("/api/v1/cost")
@RequiredArgsConstructor
public class CostReportController {

    private final CostReportService reports;
    private final RunCostService runCosts;
    private final WorkflowRunMapper runMapper;
    private final RunCostMapper costMapper;

    @Operation(summary = "Aggregate cost by DAY / WORKFLOW / RUN / NODE / PROVIDER_MODEL.")
    @GetMapping("/reports")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<?> report(@RequestParam String dimension,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(required = false) Long workflowId,
                                    @RequestHeader("X-Workspace-Id") long workspaceId) {
        try {
            CostReport report = reports.report(workspaceId,
                    new CostReportQuery(dimension, parseInstant("from", from), parseInstant("to", to), workflowId));
            return ResponseEntity.ok(R.ok(report));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(R.fail(400, e.getMessage()));
        }
    }

    @Operation(summary = "Get the cost roll-up for one run, computing it when missing.")
    @GetMapping("/runs/{runId}")
    @RequireWorkspaceRole("viewer")
    public ResponseEntity<?> runCost(@PathVariable long runId,
                                     @RequestHeader("X-Workspace-Id") long workspaceId) {
        if (!ownsRun(workspaceId, runId)) {
            return notFound(runId);
        }
        RunCostEntity cost = findCost(runId);
        if (cost == null) {
            try {
                cost = runCosts.compute(workspaceId, runId);
            } catch (IllegalArgumentException e) {
                return ResponseEntity.badRequest().body(R.fail(400, e.getMessage()));
            }
        }
        return ResponseEntity.ok(R.ok(cost));
    }

    @Operation(summary = "Recompute the cost roll-up for one run.")
    @PostMapping("/runs/{runId}/recompute")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> recompute(@PathVariable long runId,
                                       @RequestHeader("X-Workspace-Id") long workspaceId) {
        if (!ownsRun(workspaceId, runId)) {
            return notFound(runId);
        }
        try {
            return ResponseEntity.ok(R.ok(runCosts.compute(workspaceId, runId)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(R.fail(400, e.getMessage()));
        }
    }

    private boolean ownsRun(long workspaceId, long runId) {
        WorkflowRunEntity run = runMapper.selectById(runId);
        return run != null && run.getWorkspaceId() != null && run.getWorkspaceId() == workspaceId;
    }

    private RunCostEntity findCost(long runId) {
        return costMapper.selectOne(new LambdaQueryWrapper<RunCostEntity>()
                .eq(RunCostEntity::getRunId, runId)
                .last("LIMIT 1"));
    }

    private static ResponseEntity<?> notFound(long runId) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(404, "run not found: " + runId));
    }

    private static Instant parseInstant(String field, String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(field + " must be an ISO-8601 instant: " + field + "=" + value);
        }
    }
}
