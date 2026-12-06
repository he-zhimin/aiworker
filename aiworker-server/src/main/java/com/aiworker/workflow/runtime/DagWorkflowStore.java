package com.aiworker.workflow.runtime;

import com.aiworker.cost.RunCostService;
import com.aiworker.notification.WorkflowRunFailureNotifier;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunEventMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.aiworker.workflow.telemetry.RunTelemetryRecorder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

@Slf4j
@Service
public class DagWorkflowStore {
    private final WorkflowRunMapper runs;
    private final WorkflowRunStepMapper steps;
    private final WorkflowDagAttemptMapper attempts;
    private final WorkflowRunPauseMapper pauses;
    private final WorkflowEventService events;
    private final WorkflowLeaseService leases;
    private final PayloadStore payloads;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final RunTelemetryRecorder telemetry;
    private RunCostService runCosts;
    private WorkflowRunFailureNotifier runFailureNotifier;

    @Autowired
    public DagWorkflowStore(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                            WorkflowDagAttemptMapper attempts, WorkflowRunPauseMapper pauses,
                            WorkflowEventService events, WorkflowLeaseService leases,
                            PayloadStore payloads, ObjectMapper mapper,
                            RunTelemetryRecorder telemetry) {
        this(runs, steps, attempts, pauses, events, leases, payloads, mapper, Clock.systemUTC(), telemetry);
    }

    DagWorkflowStore(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                     WorkflowDagAttemptMapper attempts, WorkflowRunPauseMapper pauses,
                     WorkflowEventService events, WorkflowLeaseService leases,
                     PayloadStore payloads, ObjectMapper mapper, Clock clock,
                     RunTelemetryRecorder telemetry) {
        this.runs = runs;
        this.steps = steps;
        this.attempts = attempts;
        this.pauses = pauses;
        this.events = events;
        this.leases = leases;
        this.payloads = payloads;
        this.mapper = mapper;
        this.clock = clock;
        this.telemetry = telemetry;
    }

    @Autowired(required = false)
    public void setRunCostService(RunCostService runCosts) {
        this.runCosts = runCosts;
    }

    @Autowired(required = false)
    public void setRunFailureNotifier(WorkflowRunFailureNotifier runFailureNotifier) {
        this.runFailureNotifier = runFailureNotifier;
    }

    @Transactional
    public StartedRun start(WorkflowRunRequest request, String snapshotRef, String inputRef) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(request.workflowId());
        run.setRevisionId(request.revisionId());
        run.setWorkspaceId(request.workspaceId());
        run.setState("running");
        run.setTriggeredBy(request.triggeredBy());
        run.setInitialInputRef(inputRef);
        run.setRuntimeVersion(DagRunSnapshotService.RUNTIME_VERSION);
        run.setSnapshotRef(snapshotRef);
        run.setStartedAt(LocalDateTime.ofInstant(clock.instant(), clock.getZone()));
        runs.insert(run);
        WorkflowLease lease = leases.acquire(run, "dag-" + run.getId(), clock.instant());
        return new StartedRun(run, lease);
    }

    @Transactional
    public Claim claim(WorkflowLease lease, WorkflowStep step, int stepIndex, int attemptNo, int reworkNo) {
        WorkflowRunEntity run = requireCurrent(lease);
        String dispatchKey = DagWorkflowRunner.dispatchKey(lease.runId(), step.name(), attemptNo, reworkNo);
        WorkflowDagAttemptEntity existing = attempts.selectOne(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getDispatchKey, dispatchKey));
        if (existing != null) {
            if (existing.getWorkspaceId() != lease.workspaceId()) {
                throw new IllegalStateException("dispatch key reused outside workspace: " + dispatchKey);
            }
            if ("completed".equals(existing.getState())) {
                return new Claim(null, existing.getId(), dispatchKey, restore(existing), step, stepIndex, attemptNo, reworkNo);
            }
            throw new IllegalStateException("attempt is not replayable: runId=" + lease.runId()
                    + ", nodeName=" + step.name() + ", attemptNo=" + attemptNo
                    + ", state=" + existing.getState() + ", dispatchKey=" + dispatchKey);
        }
        Instant now = clock.instant();
        WorkflowRunStepEntity stepRow = new WorkflowRunStepEntity();
        stepRow.setRunId(lease.runId());
        stepRow.setStepIndex(stepIndex);
        stepRow.setIterationIndex(0);
        stepRow.setStepName(step.name());
        stepRow.setAgentId(step.agentId());
        stepRow.setState("running");
        stepRow.setAttemptNo(attemptNo);
        stepRow.setReworkNo(reworkNo);
        stepRow.setNodeKind(step.nodeKind().name());
        stepRow.setGeneration(lease.generation());
        stepRow.setStartedAt(LocalDateTime.ofInstant(now, clock.getZone()));
        steps.insert(stepRow);

        WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
        attempt.setRunId(lease.runId());
        attempt.setWorkspaceId(lease.workspaceId());
        attempt.setNodeName(step.name());
        attempt.setAttemptNo(attemptNo);
        attempt.setReworkNo(reworkNo);
        attempt.setDispatchKey(dispatchKey);
        attempt.setState("dispatched");
        attempt.setGeneration(lease.generation());
        attempt.setInputRef(run.getInitialInputRef());
        attempt.setCreatedAt(now);
        attempts.insert(attempt);
        events.appendOnce(lease, nodeEventId(lease, stepIndex, attemptNo, reworkNo, "started"),
                "node_started", step.name(), eventPayload(lease, step, attemptNo, reworkNo));
        return new Claim(stepRow.getId(), attempt.getId(), dispatchKey, null, step, stepIndex, attemptNo, reworkNo);
    }

    @Transactional
    public StepResult complete(WorkflowLease lease, Claim claim, StepResult result, long durationMs) {
        return complete(lease, claim, result, durationMs, null);
    }

    @Transactional
    public StepResult complete(WorkflowLease lease, Claim claim, StepResult result, long durationMs,
                               String routesJson) {
        StepResult completed = complete(lease, claim.stepId(), claim.attemptId(), result, durationMs, routesJson);
        String action = switch (result.state()) {
            case SUCCEEDED -> "succeeded";
            case SKIPPED -> "skipped";
            case FAILED -> "failed";
            case PAUSED -> "paused";
        };
        events.appendOnce(lease, nodeEventId(lease, claim.stepIndex(), claim.attemptNo(), claim.reworkNo(), action),
                "node_" + action, claim.step().name(), eventPayload(lease, claim.step(),
                claim.attemptNo(), claim.reworkNo()));
        return completed;
    }

    @Transactional
    public StepResult complete(WorkflowLease lease, long stepId, long attemptId,
                               StepResult result, long durationMs) {
        return complete(lease, stepId, attemptId, result, durationMs, null);
    }

    @Transactional
    public StepResult complete(WorkflowLease lease, long stepId, long attemptId,
                               StepResult result, long durationMs, String routesJson) {
        requireCurrent(lease);
        String state = switch (result.state()) {
            case SUCCEEDED -> "succeeded";
            case SKIPPED -> "skipped";
            case FAILED -> "failed";
            case PAUSED -> "paused";
        };
        String outputRef = result.outputPayloadUri();
        if (result.state() == StepResult.State.SUCCEEDED && outputRef == null) {
            NodeOutput output = NodeOutputCodec.from(result);
            outputRef = "json".equals(output.contentType())
                    ? payloads.storeJson(lease.workspaceId(), output.value())
                    : payloads.storeString(lease.workspaceId(), output.value() == null ? "" : output.value().toString(),
                    output.contentType());
        }
        Instant now = clock.instant();
        StepResult.StepUsage usage = result.usage();
        int updated = steps.completeFenced(stepId, lease.runId(), lease.generation(), state, outputRef,
                result.outputSummary(), result.outputContentType(), result.errorMessage(),
                durationMs, usage == null ? null : usage.promptTokens(),
                usage == null ? null : usage.completionTokens(),
                LocalDateTime.ofInstant(now, clock.getZone()), routesJson);
        if (updated != 1) throw lost(lease, "complete step");
        String attemptState = "succeeded".equals(state) || "skipped".equals(state) ? "completed" : state;
        updated = attempts.completeFenced(attemptId, lease.runId(), lease.workspaceId(), lease.generation(),
                attemptState, outputRef, result.errorMessage(), now);
        if (updated != 1) throw lost(lease, "complete attempt");
        if (result.state() != StepResult.State.SUCCEEDED) return result;
        return StepResult.succeeded(outputRef, result.outputContentType(), result.outputValue(),
                result.outputSummary(), result.usage());
    }

    @Transactional
    public StepResult pauseAttempt(WorkflowLease lease, Claim claim, StepResult result, long durationMs) {
        requireCurrent(lease);
        StepResult completed = complete(lease, claim, result, durationMs);
        if (pauses.attachAttempt(lease.runId(), claim.stepId(), result.pauseToken(),
                claim.attemptNo(), claim.reworkNo()) != 1) {
            throw lost(lease, "attach pause attempt");
        }
        return completed;
    }

    @Transactional
    public void pauseRun(WorkflowLease lease) {
        requireCurrent(lease);
        if (runs.pause(lease.runId(), lease.workspaceId(), lease.owner(), lease.generation(), clock.instant()) != 1) {
            throw lost(lease, "pause run");
        }
    }

    @Transactional
    public WorkflowRunResult finish(WorkflowLease lease, String state, String finalOutputRef, String errorMessage) {
        WorkflowRunEntity run = requireCurrent(lease);
        events.appendOnce(lease, "dag-" + lease.runId() + "-run_completed", "run_completed", null,
                Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION, "state", state,
                        "generation", lease.generation()));
        Instant now = clock.instant();
        int updated = runs.finish(lease.runId(), lease.workspaceId(), lease.owner(), lease.generation(), now,
                state, finalOutputRef, errorMessage, LocalDateTime.ofInstant(now, clock.getZone()));
        if (updated != 1) throw lost(lease, "finish run");
        try {
            LocalDateTime completedAt = LocalDateTime.ofInstant(now, clock.getZone());
            long totalMs = run.getStartedAt() == null ? 0L
                    : Duration.between(run.getStartedAt(), completedAt).toMillis();
            long queueWaitMs = (run.getCreateTime() == null || run.getStartedAt() == null) ? 0L
                    : Duration.between(run.getCreateTime(), run.getStartedAt()).toMillis();
            telemetry.recordRun(lease, state, Math.max(0L, totalMs), Math.max(0L, queueWaitMs));
        } catch (RuntimeException e) {
            // telemetry must never fail a completed run
        }
        if (runCosts != null) {
            try {
                runCosts.compute(lease.runId());
            } catch (RuntimeException e) {
                // derived data; a failed roll-up must never fail a completed run
                log.warn("run cost roll-up failed: runId={}, workspaceId={}",
                        lease.runId(), lease.workspaceId(), e);
            }
        }
        if (runFailureNotifier != null && "failed".equalsIgnoreCase(state)) {
            try {
                runFailureNotifier.notifyFailure(lease.runId(), lease.workspaceId(),
                        run.getTriggeredBy(), errorMessage);
            } catch (RuntimeException e) {
                // notifications are advisory; never fail an already-finished run
                log.warn("run failure notification failed: runId={}, workspaceId={}",
                        lease.runId(), lease.workspaceId(), e);
            }
        }
        return new WorkflowRunResult(lease.runId(), state, finalOutputRef, errorMessage);
    }

    @Transactional
    public WorkflowRunResult failForManualReview(WorkflowLease lease) {
        requireCurrent(lease);
        String error = "needs_manual_review: runId=" + lease.runId() + ", workspaceId=" + lease.workspaceId()
                + ", generation=" + lease.generation() + "; dispatched attempt may have external side effects";
        attempts.markUnconfirmedForReview(lease.runId(), lease.workspaceId(), error, clock.instant());
        return finish(lease, "failed", null, error);
    }

    private WorkflowRunEntity requireCurrent(WorkflowLease lease) {
        WorkflowRunEntity run = runs.selectForUpdate(lease.runId(), lease.workspaceId());
        if (run == null || !lease.owner().equals(run.getLeaseOwner())
                || run.getLeaseGeneration() != lease.generation() || !"running".equals(run.getState())
                || run.getLeaseExpiresAt() == null || !run.getLeaseExpiresAt().isAfter(clock.instant())) {
            throw lost(lease, "fenced write");
        }
        return run;
    }

    private StepResult restore(WorkflowDagAttemptEntity attempt) {
        if (attempt.getOutputRef() == null) return StepResult.skipped("completed without output");
        WorkflowRunStepEntity step = steps.selectOne(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, attempt.getRunId())
                .eq(WorkflowRunStepEntity::getStepName, attempt.getNodeName())
                .eq(WorkflowRunStepEntity::getAttemptNo, attempt.getAttemptNo())
                .eq(WorkflowRunStepEntity::getReworkNo, attempt.getReworkNo()));
        String type = step == null ? "text" : step.getOutputContentType();
        Object value = "json".equals(type) ? payloads.readJson(attempt.getOutputRef(), Object.class)
                : payloads.readString(attempt.getOutputRef());
        StepResult.StepUsage usage = step == null || step.getTokenInput() == null || step.getTokenOutput() == null
                ? null
                : new StepResult.StepUsage(step.getTokenInput(), step.getTokenOutput(), 0, 0, 0, null, null);
        return StepResult.succeeded(attempt.getOutputRef(), type, value, null, usage);
    }

    public record StartedRun(WorkflowRunEntity run, WorkflowLease lease) {
    }

    public record Claim(Long stepId, Long attemptId, String dispatchKey, StepResult existingResult,
                        WorkflowStep step, int stepIndex, int attemptNo, int reworkNo) {
    }

    public static Map<String, Object> eventPayload(WorkflowLease lease, WorkflowStep step,
                                                    int attemptNo, int reworkNo) {
        return Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION,
                "nodeKind", step.nodeKind().name(), "generation", lease.generation(),
                "attempt", attemptNo, "rework", reworkNo, "dispatchKey",
                DagWorkflowRunner.dispatchKey(lease.runId(), step.name(), attemptNo, reworkNo));
    }

    public static String nodeEventId(WorkflowLease lease, int stepIndex, int attemptNo,
                                     int reworkNo, String action) {
        return "dag-" + lease.runId() + "-" + stepIndex + "-" + attemptNo + "-" + reworkNo + "-" + action;
    }

    private LeaseLostException lost(WorkflowLease lease, String operation) {
        return new LeaseLostException("Workflow lease lost: runId=" + lease.runId() + ", workspaceId="
                + lease.workspaceId() + ", owner=" + lease.owner() + ", generation=" + lease.generation()
                + ", operation=" + operation);
    }
}
