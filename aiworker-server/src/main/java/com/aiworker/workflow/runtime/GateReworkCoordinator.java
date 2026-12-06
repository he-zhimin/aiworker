package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.ReworkPolicy;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Applies {@code loop}/{@code reject} quality-gate failures by opening a new
 * rework generation inside the same run: bumps {@code current_rework_no}
 * behind the lease fence, carries unaffected rows forward, and drops the
 * affected nodes from the scheduler state so they run again.
 *
 * <p>Budget follows the step's {@code maxReworks} (default 1). Returning
 * {@code -1} means the budget is exhausted or {@code rejectTo} is invalid;
 * the caller must fail the run with an actionable message.
 */
@Service
public class GateReworkCoordinator {

    private final WorkflowRunMapper runs;
    private final WorkflowRunStepMapper steps;
    private final WorkflowRunPauseMapper pauses;
    private final WorkflowEventService events;
    private final ReworkPolicyEngine reworks = new ReworkPolicyEngine();

    public GateReworkCoordinator(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                                 WorkflowRunPauseMapper pauses, WorkflowEventService events) {
        this.runs = runs;
        this.steps = steps;
        this.pauses = pauses;
        this.events = events;
    }

    @Transactional
    public int begin(WorkflowLease lease, WorkflowGraph graph, WorkflowStep failed, String rejectTo,
                     Long gateId, String gateName, List<WorkflowRunStepEntity> rows,
                     WorkflowRunContext context, Map<String, DagNodeStatus> statuses,
                     Map<String, Set<String>> routes) {
        WorkflowRunEntity run = runs.selectForUpdate(lease.runId(), lease.workspaceId());
        if (run == null) {
            throw new LeaseLostException("workflow run not found: runId=" + lease.runId()
                    + ", workspaceId=" + lease.workspaceId());
        }
        int max = failed.maxReworks() == null ? 1 : failed.maxReworks();
        int current = run.getCurrentReworkNo();
        if (current >= max) {
            return -1;
        }
        boolean loop = rejectTo == null || rejectTo.isBlank() || rejectTo.equals(failed.name());
        if (rejectTo == null || rejectTo.isBlank()) {
            return -1;
        }
        Set<String> affected;
        try {
            affected = affectedNodes(graph, failed, rejectTo, loop);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("quality gate rework target invalid: stepName="
                    + failed.name() + ", rejectTo=" + rejectTo + ", " + e.getMessage(), e);
        }
        int reworkNo = current + 1;
        Instant now = Clock.systemUTC().instant();
        if (runs.advanceRework(lease.runId(), lease.workspaceId(), lease.owner(), lease.generation(),
                reworkNo, now) != 1) {
            throw new LeaseLostException("Workflow lease lost: runId=" + lease.runId()
                    + ", workspaceId=" + lease.workspaceId() + ", operation=advance rework");
        }
        carryForward(lease.runId(), rows, affected, reworkNo, lease);
        statuses.keySet().removeAll(affected);
        routes.keySet().removeAll(affected);
        for (String name : affected) {
            WorkflowStep step = graph.steps().stream()
                    .filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
            if (step != null) context.removeOutput(step.outputVar());
        }
        Map<String, Object> payload = new java.util.HashMap<>();
        if (gateId != null) payload.put("gateId", gateId);
        payload.put("gateName", gateName == null ? failed.name() : gateName);
        payload.put("rework", reworkNo);
        payload.put("affected", new ArrayList<>(affected));
        events.append(lease, loop ? "gate_loop" : "gate_reject", failed.name(), payload);
        return reworkNo;
    }

    /** Exposed for callers that need the scope before {@link #begin} mutates state. */
    public Set<String> affectedNodes(WorkflowGraph graph, WorkflowStep failed, String rejectTo, boolean loop) {
        Set<String> scope = new LinkedHashSet<>();
        ReworkPolicy policy = failed.reworkPolicy();
        if (policy == ReworkPolicy.FULL_REDO) {
            scope.addAll(reworks.affectedNodes(graph, failed.name(), rejectTo, ReworkDecision.FULL_REDO));
        } else {
            scope.addAll(descendants(graph, rejectTo));
            Set<String> pathToFailed = new HashSet<>();
            for (WorkflowStep step : graph.steps()) {
                if (step.name().equals(rejectTo) || reaches(step.name(), failed.name(), graph)) {
                    pathToFailed.add(step.name());
                }
            }
            scope.retainAll(pathToFailed);
        }
        Set<String> affected = new LinkedHashSet<>(scope);
        affected.add(failed.name());
        affected.addAll(descendants(graph, failed.name()));
        if (loop) {
            affected.add(rejectTo);
        }
        return affected;
    }

    private void carryForward(long runId, List<WorkflowRunStepEntity> rows, Set<String> affected,
                              int reworkNo, WorkflowLease lease) {
        for (WorkflowRunStepEntity row : rows) {
            if (affected.contains(row.getStepName()) || row.getState() == null
                    || !Set.of("succeeded", "failed", "skipped", "paused").contains(row.getState())) {
                continue;
            }
            WorkflowRunStepEntity copy = new WorkflowRunStepEntity();
            copy.setRunId(runId);
            copy.setStepIndex(row.getStepIndex());
            copy.setIterationIndex(row.getIterationIndex());
            copy.setStepName(row.getStepName());
            copy.setAgentId(row.getAgentId());
            copy.setState(row.getState());
            copy.setInputRef(row.getInputRef());
            copy.setOutputRef(row.getOutputRef());
            copy.setOutputSummary(row.getOutputSummary());
            copy.setOutputContentType(row.getOutputContentType());
            copy.setErrorMessage(row.getErrorMessage());
            copy.setDurationMs(row.getDurationMs());
            copy.setTokenInput(row.getTokenInput());
            copy.setTokenOutput(row.getTokenOutput());
            copy.setStartedAt(row.getStartedAt());
            copy.setCompletedAt(row.getCompletedAt());
            copy.setAttemptNo(row.getAttemptNo());
            copy.setReworkNo(reworkNo);
            copy.setNodeKind(row.getNodeKind());
            copy.setGeneration(lease.generation());
            copy.setRoutesJson(row.getRoutesJson());
            steps.insert(copy);
            if ("paused".equals(row.getState())
                    && pauses.rebindStep(runId, row.getId(), copy.getId()) != 1) {
                throw new IllegalStateException("DAG carried pause rebind conflicted: runId=" + runId
                        + ", stepName=" + row.getStepName() + ", oldStepId=" + row.getId());
            }
        }
    }

    private static Set<String> descendants(WorkflowGraph graph, String start) {
        Set<String> visited = new LinkedHashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(start);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            if (!visited.add(current)) continue;
            for (var edge : graph.edges()) {
                if (edge.from().equals(current) && edge.kind() != EdgeKind.FAILURE) {
                    pending.addLast(edge.to());
                }
            }
        }
        return visited;
    }

    private static boolean reaches(String from, String target, WorkflowGraph graph) {
        Set<String> visited = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(from);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            if (!visited.add(current)) continue;
            if (current.equals(target)) return true;
            for (var edge : graph.edges()) {
                if (edge.from().equals(current)) pending.addLast(edge.to());
            }
        }
        return false;
    }
}
