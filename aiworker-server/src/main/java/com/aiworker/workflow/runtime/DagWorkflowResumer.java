package com.aiworker.workflow.runtime;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.hook.event.WorkflowGateEvent;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class DagWorkflowResumer {
    private final WorkflowRunMapper runs;
    private final WorkflowRunStepMapper steps;
    private final WorkflowRunPauseMapper pauses;
    private final WorkflowDagAttemptMapper attempts;
    private final WorkflowEventService events;
    private final DagRunSnapshotService snapshots;
    private final DagWorkflowRunner runner;
    private final WorkflowLeaseService leases;
    private final DagScheduler scheduler;
    private final PayloadStore payloads;
    private final ObjectMapper mapper;
    private final WorkflowParser parser;
    private final ReworkPolicyEngine reworks;
    private final RunWorkspaceService runWorkspace;
    private final RunCheckpointService checkpoints;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher publisher;
    private final AgentQualityGateService qualityGates;
    private final GateReworkCoordinator gateRework;
    private final Clock clock;
    private final Duration leaseDuration;

    public DagWorkflowResumer(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                              WorkflowRunPauseMapper pauses, WorkflowDagAttemptMapper attempts,
                              WorkflowEventService events, DagRunSnapshotService snapshots, DagWorkflowRunner runner,
                              WorkflowLeaseService leases, DagScheduler scheduler,
                              PayloadStore payloads, ObjectMapper mapper, WorkflowParser parser,
                              RunWorkspaceService runWorkspace, RunCheckpointService checkpoints,
                              PlatformTransactionManager transactionManager,
                              ApplicationEventPublisher publisher,
                              AgentQualityGateService qualityGates,
                              GateReworkCoordinator gateRework,
                              @org.springframework.beans.factory.annotation.Value("${aiworker.workflow.dag-runtime.lease-seconds:30}") long leaseSeconds) {
        this.runs = runs;
        this.steps = steps;
        this.pauses = pauses;
        this.attempts = attempts;
        this.events = events;
        this.snapshots = snapshots;
        this.runner = runner;
        this.leases = leases;
        this.scheduler = scheduler;
        this.payloads = payloads;
        this.mapper = mapper;
        this.parser = parser;
        this.reworks = new ReworkPolicyEngine();
        this.runWorkspace = runWorkspace;
        this.checkpoints = checkpoints;
        this.transactions = new TransactionTemplate(transactionManager);
        this.publisher = publisher;
        this.qualityGates = qualityGates;
        this.gateRework = gateRework;
        this.clock = Clock.systemUTC();
        this.leaseDuration = Duration.ofSeconds(leaseSeconds);
    }

    public WorkflowResumer.Outcome resume(String pauseToken, WorkflowResumer.ResumeOutcome outcome,
                                         byte[] resumePayloadBody) {
        Settlement settlement = transactions.execute(status -> settle(pauseToken, outcome, resumePayloadBody));
        if (settlement == null) return WorkflowResumer.Outcome.notFound(pauseToken);
        if (settlement.outcome != null) {
            if (settlement.run != null) {
                WorkflowRunEntity run = settlement.run;
                publisher.publishEvent(new WorkflowCompletionEvent(run.getId(), run.getWorkflowId(),
                        run.getRevisionId(), run.getWorkspaceId(), "failed", null, settlement.outcome.errorMessage()));
            }
            return settlement.outcome;
        }
        boolean completed = false;
        try {
            restoreWorkspaceIfMissing(settlement.snapshot, settlement.lease);
            WorkflowRunResult result = runner.resume(settlement.snapshot, settlement.lease);
            completed = true;
            return WorkflowResumer.Outcome.continued(result);
        } finally {
            if (completed) runner.release(settlement.lease);
        }
    }

    private void restoreWorkspaceIfMissing(DagRunSnapshot snapshot, WorkflowLease lease) {
        long workspaceId = snapshot.workspaceId();
        long runId = lease.runId();
        try {
            runWorkspace.resolveExisting(workspaceId, runId);
            return;
        } catch (IllegalStateException missing) {
            RunCheckpointEntity checkpoint = checkpoints.latest(runId, workspaceId)
                    .orElseThrow(() -> new IllegalStateException("run workspace missing and no checkpoint"
                            + " available: workspaceId=" + workspaceId + ", runId=" + runId, missing));
            checkpoints.restore(runId, workspaceId, checkpoint.getId());
        }
    }

    private Settlement settle(String pauseToken, WorkflowResumer.ResumeOutcome outcome, byte[] body) {
        WorkflowRunPauseEntity located = pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getPauseToken, pauseToken));
        if (located == null) return null;
        WorkflowRunEntity unlocked = runs.selectById(located.getRunId());
        if (unlocked == null) return null;
        WorkflowRunEntity run = runs.selectForUpdate(located.getRunId(), unlocked.getWorkspaceId());
        if (run == null) return null;
        WorkflowRunPauseEntity pause = pauses.selectOpenByTokenForUpdate(pauseToken);
        if (pause == null) {
            WorkflowRunPauseEntity resolved = pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                    .eq(WorkflowRunPauseEntity::getPauseToken, pauseToken));
            if (resolved == null) return null;
            WorkflowRunEntity completed = runs.selectById(resolved.getRunId());
            return Settlement.already(resolved.getRunId(), completed != null && "failed".equals(completed.getState())
                    ? completed : null);
        }
        if (!pause.getRunId().equals(run.getId())) {
            throw new IllegalStateException("DAG pause token changed run while settling: pauseToken=" + pauseToken
                    + ", expectedRunId=" + run.getId() + ", actualRunId=" + pause.getRunId());
        }
        if (run == null || !"paused".equals(run.getState())
                || !DagRunSnapshotService.RUNTIME_VERSION.equals(run.getRuntimeVersion())) {
            throw new IllegalStateException("DAG pause cannot be settled: runId=" + pause.getRunId()
                    + ", state=" + (run == null ? null : run.getState()));
        }
        DagRunSnapshot snapshot = snapshots.load(run, payloads, mapper);
        WorkflowGraph graph = parser.parse(snapshot.graphJson());
        if ("await_gate".equals(pause.getPauseKind()) || "await_gate_publish".equals(pause.getPauseKind())) {
            return settleGate(run, pause, snapshot, graph, outcome, body);
        }
        WorkflowRunStepEntity approvalStep = steps.selectById(pause.getStepId());
        if (approvalStep == null || !approvalStep.getRunId().equals(run.getId())
                || !"paused".equals(approvalStep.getState())
                || approvalStep.getStepIndex() == null
                || approvalStep.getStepIndex() < 0 || approvalStep.getStepIndex() >= graph.steps().size()) {
            throw new IllegalStateException("DAG pause step is invalid: runId=" + run.getId()
                    + ", stepId=" + pause.getStepId());
        }
        WorkflowStep approval = graph.steps().get(approvalStep.getStepIndex());
        if (!approval.name().equals(approvalStep.getStepName())) {
            throw new IllegalStateException("DAG pause step identity mismatch: runId=" + run.getId()
                    + ", stepIndex=" + approvalStep.getStepIndex() + ", stepName=" + approvalStep.getStepName());
        }
        List<WorkflowRunStepEntity> currentRows = currentSteps(run.getId());
        int reworkNo = run.getCurrentReworkNo();
        boolean approved = outcome == WorkflowResumer.ResumeOutcome.APPROVED;
        String outputRef = null;
        String routesJson = null;
        String failure = null;
        if (approved) {
            outputRef = body == null || body.length == 0
                    ? payloads.storeJson(run.getWorkspaceId(), Map.of("outcome", outcome.token()))
                    : payloads.storeBytes(run.getWorkspaceId(), body, "application/octet-stream");
            WorkflowRunContext context = hydrate(run.getId(), snapshot, graph, currentRows);
            context.mergeOutput(approval.outputVar(), "json".equals(approval.effectiveOutputContentType())
                    ? payloads.readJson(outputRef, Object.class) : payloads.readString(outputRef));
            Set<String> selected = scheduler.selectedSuccessors(graph, approval.name(), DagNodeStatus.SUCCEEDED,
                    context.outputs());
            routesJson = serializeRoutes(graph, approval.name(), selected);
        } else if (outcome == WorkflowResumer.ResumeOutcome.REJECTED) {
            if (approval.rejectTo() == null || approval.rejectTo().isBlank()) {
                failure = "approval reworks_exhausted or rejectTo missing: runId=" + run.getId()
                        + ", stepName=" + approval.name() + ", maxReworks=" + approval.maxReworks();
            } else if (reworks.rework(approval, reworkNo) == ReworkDecision.NONE) {
                failure = "approval reworks_exhausted: runId=" + run.getId() + ", stepName=" + approval.name()
                        + ", completedReworks=" + reworkNo + ", maxReworks=" + approval.maxReworks();
            }
        } else {
            failure = "paused step '" + approval.name() + "' " + outcome.token() + ": runId=" + run.getId();
        }

        Instant now = clock.instant();
        pause.setResumedAt(LocalDateTime.ofInstant(now, clock.getZone()));
        pause.setResumeOutcome(outcome.token());
        if (body != null && body.length > 0) {
            pause.setResumePayloadRef(payloads.storeBytes(run.getWorkspaceId(), body, "application/octet-stream"));
        }
        pauses.updateById(pause);
        approvalStep.setState(approved ? "succeeded" : "failed");
        approvalStep.setOutputRef(outputRef);
        approvalStep.setOutputContentType(outputRef == null ? null
                : body == null || body.length == 0 ? "json" : approval.effectiveOutputContentType());
        approvalStep.setOutputSummary("resumed: " + outcome.token());
        approvalStep.setErrorMessage(approved ? null : failure == null ? "approval " + outcome.token() : failure);
        approvalStep.setRoutesJson(routesJson);
        approvalStep.setCompletedAt(LocalDateTime.ofInstant(now, clock.getZone()));
        steps.updateById(approvalStep);
        WorkflowDagAttemptEntity attempt = attempts.selectOne(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, run.getId())
                .eq(WorkflowDagAttemptEntity::getNodeName, approval.name())
                .eq(WorkflowDagAttemptEntity::getAttemptNo, approvalStep.getAttemptNo())
                .orderByDesc(WorkflowDagAttemptEntity::getId).last("LIMIT 1"));
        if (attempt == null || attempts.resolvePaused(attempt.getId(), run.getId(), attempt.getGeneration(),
                approved ? "completed" : failure != null ? "failed" : "superseded", outputRef,
                approved ? null : approvalStep.getErrorMessage(), now) != 1) {
            throw new IllegalStateException("DAG approval attempt settlement conflicted: runId=" + run.getId()
                    + ", stepName=" + approval.name() + ", attemptNo=" + approvalStep.getAttemptNo());
        }

        if (failure != null) {
            events.appendPausedOnce(run.getId(), run.getWorkspaceId(),
                    resumeEventId(run.getId(), approvalStep, "failed"), "node_failed", approval.name(),
                    Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION, "state", "failed"));
            events.appendPausedOnce(run.getId(), run.getWorkspaceId(),
                    "dag-" + run.getId() + "-run_completed", "run_completed", null,
                    Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION, "state", "failed",
                            "generation", run.getLeaseGeneration()));
            if (runs.finishPaused(run.getId(), run.getWorkspaceId(), run.getLeaseGeneration(), failure,
                    LocalDateTime.ofInstant(now, clock.getZone())) != 1) {
                throw new IllegalStateException("DAG pause settlement conflicted: runId=" + run.getId());
            }
            return Settlement.failed(WorkflowResumer.Outcome.failed(run.getId(), failure), run);
        }
        if (!approved) {
            Set<String> affected = affectedReworkNodes(graph, approval.name(), approval.rejectTo(),
                    reworks.rework(approval, reworkNo));
            reworkNo++;
            WorkflowRunEntity running = runs.selectById(run.getId());
            running.setCurrentReworkNo(reworkNo);
            running.setLeaseOwner("dag-resume-" + run.getId() + "-" + reworkNo);
            running.setLeaseExpiresAt(now.plus(leaseDuration));
            if (runs.resumePaused(run.getId(), run.getWorkspaceId(), run.getLeaseGeneration(), reworkNo,
                    running.getLeaseOwner(), running.getLeaseExpiresAt()) != 1) {
                throw new IllegalStateException("DAG resume conflicted: runId=" + run.getId());
            }
            running = runs.selectById(run.getId());
            WorkflowLease lease = toLease(running);
            appendResumeEvent(lease, approval, approvalStep, false);
            carryForwardUnaffected(run.getId(), currentRows, affected, reworkNo, lease);
            return Settlement.running(snapshot, lease);
        }
        WorkflowRunEntity running = runs.selectById(run.getId());
        running.setLeaseOwner("dag-resume-" + run.getId());
        running.setLeaseExpiresAt(now.plus(leaseDuration));
        if (runs.resumePaused(run.getId(), run.getWorkspaceId(), run.getLeaseGeneration(), reworkNo,
                running.getLeaseOwner(), running.getLeaseExpiresAt()) != 1) {
            throw new IllegalStateException("DAG resume conflicted: runId=" + run.getId());
        }
        WorkflowLease lease = toLease(runs.selectById(run.getId()));
        appendResumeEvent(lease, approval, approvalStep, true);
        return Settlement.running(snapshot, lease);
    }

    /**
     * Settles an {@code await_gate} / {@code await_gate_publish} pause. The
     * anchored node row already succeeded; approving only re-opens the lease,
     * while rejecting applies the gate's {@code onFailure} policy
     * ({@code fail}/{@code human} fail the run, {@code loop} re-runs the
     * anchored node, {@code reject} rewinds to the step's {@code rejectTo}).
     */
    private Settlement settleGate(WorkflowRunEntity run, WorkflowRunPauseEntity pause,
                                  DagRunSnapshot snapshot, WorkflowGraph graph,
                                  WorkflowResumer.ResumeOutcome outcome, byte[] body) {
        WorkflowRunStepEntity anchor = steps.selectById(pause.getStepId());
        if (anchor == null || !anchor.getRunId().equals(run.getId())
                || anchor.getStepIndex() == null || anchor.getStepIndex() < 0
                || anchor.getStepIndex() >= graph.steps().size()) {
            throw new IllegalStateException("DAG gate pause step is invalid: runId=" + run.getId()
                    + ", stepId=" + pause.getStepId());
        }
        WorkflowStep step = graph.steps().get(anchor.getStepIndex());
        if (!step.name().equals(anchor.getStepName())) {
            throw new IllegalStateException("DAG gate pause step identity mismatch: runId=" + run.getId()
                    + ", stepIndex=" + anchor.getStepIndex() + ", stepName=" + anchor.getStepName());
        }
        if (!"succeeded".equals(anchor.getState())) {
            throw new IllegalStateException("DAG gate pause anchor is not succeeded: runId=" + run.getId()
                    + ", stepName=" + anchor.getStepName() + ", state=" + anchor.getState());
        }
        if (anchor.getReworkNo() == null || anchor.getReworkNo() != run.getCurrentReworkNo()) {
            throw new IllegalStateException("DAG gate pause is stale: runId=" + run.getId()
                    + ", stepName=" + anchor.getStepName() + ", pauseRework=" + anchor.getReworkNo()
                    + ", currentRework=" + run.getCurrentReworkNo());
        }
        String stage = "await_gate_publish".equals(pause.getPauseKind())
                ? "before_publish" : "after_execution";
        Instant now = clock.instant();
        pause.setResumedAt(LocalDateTime.ofInstant(now, clock.getZone()));
        pause.setResumeOutcome(outcome.token());
        if (body != null && body.length > 0) {
            pause.setResumePayloadRef(payloads.storeBytes(run.getWorkspaceId(), body, "application/octet-stream"));
        }
        pauses.updateById(pause);

        if (outcome == WorkflowResumer.ResumeOutcome.APPROVED) {
            resumeGateLease(run, now, run.getCurrentReworkNo());
            WorkflowLease lease = toLease(runs.selectById(run.getId()));
            events.appendOnce(lease, gateEventId(lease.runId(), pause, "approved"),
                    "gate_approved", step.name(), gatePayload(pause, stage, lease.generation(), Map.of()));
            publishGateEvent("gate_approved", run, pause, step, lease.generation(), stage,
                    Map.of("state", "approved"));
            return Settlement.running(snapshot, lease);
        }
        if (outcome != WorkflowResumer.ResumeOutcome.REJECTED) {
            return failGate(run, pause, step, stage, "manual gate '" + pause.getGateName() + "' "
                    + outcome.token() + ": runId=" + run.getId() + ", gateId=" + pause.getGateId()
                    + ", stepName=" + step.name());
        }
        String policy = resolveGatePolicy(run.getWorkspaceId(), pause);
        boolean loop = "loop".equals(policy);
        boolean reject = "reject".equals(policy);
        if (!loop && !reject) {
            return failGate(run, pause, step, stage, "manual gate rejected: runId=" + run.getId()
                    + ", gateId=" + pause.getGateId() + ", gateName=" + pause.getGateName()
                    + ", stepName=" + step.name() + ", onFailure=" + policy);
        }
        int max = step.maxReworks() == null ? 1 : step.maxReworks();
        int current = run.getCurrentReworkNo();
        if (current >= max) {
            return failGate(run, pause, step, stage, "manual gate reworks_exhausted: runId=" + run.getId()
                    + ", gateId=" + pause.getGateId() + ", gateName=" + pause.getGateName()
                    + ", stepName=" + step.name() + ", completedReworks=" + current
                    + ", maxReworks=" + max);
        }
        String target = loop ? step.name() : step.rejectTo();
        if (target == null || target.isBlank()) {
            return failGate(run, pause, step, stage, "manual gate reject requires rejectTo: runId="
                    + run.getId() + ", gateId=" + pause.getGateId() + ", gateName=" + pause.getGateName()
                    + ", stepName=" + step.name());
        }
        Set<String> affected;
        try {
            affected = gateRework.affectedNodes(graph, step, target, loop);
        } catch (IllegalArgumentException e) {
            return failGate(run, pause, step, stage, "manual gate rework target invalid: runId="
                    + run.getId() + ", gateId=" + pause.getGateId() + ", stepName=" + step.name()
                    + ", rejectTo=" + target + ", " + e.getMessage());
        }
        List<WorkflowRunStepEntity> currentRows = currentSteps(run.getId());
        int reworkNo = current + 1;
        resumeGateLease(run, now, reworkNo);
        WorkflowLease lease = toLease(runs.selectById(run.getId()));
        Map<String, Object> payload = gatePayload(pause, stage, lease.generation(),
                Map.of("rework", reworkNo, "affected", new ArrayList<>(affected)));
        events.appendOnce(lease, gateEventId(lease.runId(), pause, "rejected"),
                "gate_rejected", step.name(), payload);
        publishGateEvent("gate_rejected", run, pause, step, lease.generation(), stage,
                Map.of("rework", reworkNo, "affected", new ArrayList<>(affected)));
        carryForwardUnaffected(run.getId(), currentRows, affected, reworkNo, lease);
        return Settlement.running(snapshot, lease);
    }

    private void resumeGateLease(WorkflowRunEntity run, Instant now, int reworkNo) {
        WorkflowRunEntity running = runs.selectById(run.getId());
        running.setLeaseOwner("dag-gate-" + run.getId() + "-" + reworkNo);
        running.setLeaseExpiresAt(now.plus(leaseDuration));
        if (runs.resumePaused(run.getId(), run.getWorkspaceId(), run.getLeaseGeneration(), reworkNo,
                running.getLeaseOwner(), running.getLeaseExpiresAt()) != 1) {
            throw new IllegalStateException("DAG gate resume conflicted: runId=" + run.getId());
        }
    }

    private Settlement failGate(WorkflowRunEntity run, WorkflowRunPauseEntity pause, WorkflowStep step,
                                String stage, String failure) {
        Instant now = clock.instant();
        events.appendPausedOnce(run.getId(), run.getWorkspaceId(),
                gateEventId(run.getId(), pause, "rejected"), "gate_rejected", step.name(),
                gatePayload(pause, stage, run.getLeaseGeneration(), Map.of("state", "failed")));
        events.appendPausedOnce(run.getId(), run.getWorkspaceId(),
                "dag-" + run.getId() + "-run_completed", "run_completed", null,
                Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION, "state", "failed",
                        "generation", run.getLeaseGeneration()));
        if (runs.finishPaused(run.getId(), run.getWorkspaceId(), run.getLeaseGeneration(), failure,
                LocalDateTime.ofInstant(now, clock.getZone())) != 1) {
            throw new IllegalStateException("DAG gate settlement conflicted: runId=" + run.getId());
        }
        publishGateEvent("gate_rejected", run, pause, step, run.getLeaseGeneration(), stage,
                Map.of("state", "failed"));
        return Settlement.failed(WorkflowResumer.Outcome.failed(run.getId(), failure), run);
    }

    private String resolveGatePolicy(long workspaceId, WorkflowRunPauseEntity pause) {
        if (pause.getGateId() == null) return "fail";
        AgentQualityGateEntity gate = qualityGates.find(workspaceId, pause.getGateId());
        return gate == null || gate.getOnFailure() == null ? "fail" : gate.getOnFailure();
    }

    private Map<String, Object> gatePayload(WorkflowRunPauseEntity pause, String stage, long generation,
                                             Map<String, Object> extra) {
        Map<String, Object> payload = new HashMap<>();
        if (pause.getGateId() != null) payload.put("gateId", pause.getGateId());
        payload.put("gateName", pause.getGateName() == null ? "" : pause.getGateName());
        payload.put("gateStage", stage);
        payload.put("gateMode", "manual");
        payload.put("generation", generation);
        if (extra != null) payload.putAll(extra);
        return payload;
    }

    private static String gateEventId(long runId, WorkflowRunPauseEntity pause, String action) {
        return "dag-" + runId + "-gate-" + (pause.getGateId() == null ? "none" : pause.getGateId())
                + "-" + pause.getReworkNo() + "-" + action;
    }

    private void publishGateEvent(String action, WorkflowRunEntity run, WorkflowRunPauseEntity pause,
                                  WorkflowStep step, long generation, String stage,
                                  Map<String, Object> extra) {
        Map<String, Object> payload = new HashMap<>(extra);
        payload.put("gateStage", stage);
        payload.put("gateMode", "manual");
        payload.put("generation", generation);
        try {
            publisher.publishEvent(WorkflowGateEvent.of(action, run.getWorkspaceId(), run.getId(),
                    step.agentId(), generation, pause.getGateId(), pause.getGateName(), payload));
        } catch (RuntimeException ignored) {
            // Hook delivery is best-effort; the run event log is the source of truth.
        }
    }

    private void appendResumeEvent(WorkflowLease lease, WorkflowStep approval,
                                   WorkflowRunStepEntity row, boolean succeeded) {
        events.appendOnce(lease, resumeEventId(lease.runId(), row, succeeded ? "succeeded" : "failed"),
                succeeded ? "node_succeeded" : "node_failed", approval.name(),
                DagWorkflowStore.eventPayload(lease, approval, row.getAttemptNo(), row.getReworkNo()));
    }

    private void carryForwardUnaffected(long runId, List<WorkflowRunStepEntity> rows, Set<String> affected,
                                        int reworkNo, WorkflowLease lease) {
        for (WorkflowRunStepEntity row : rows) {
            if (affected.contains(row.getStepName()) || row.getState() == null
                    || !Set.of("succeeded", "failed", "skipped", "paused").contains(row.getState())) continue;
            carryForwardRow(runId, row, row.getState(), reworkNo, lease);
        }
    }

    private void carryForwardRow(long runId, WorkflowRunStepEntity row, String state,
                                 int reworkNo, WorkflowLease lease) {
        WorkflowRunStepEntity copy = new WorkflowRunStepEntity();
        copy.setRunId(runId);
            copy.setStepIndex(row.getStepIndex());
            copy.setIterationIndex(row.getIterationIndex());
            copy.setStepName(row.getStepName());
            copy.setAgentId(row.getAgentId());
            copy.setState(state);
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
            if ("paused".equals(state)
                    && pauses.rebindStep(runId, row.getId(), copy.getId()) != 1) {
                throw new IllegalStateException("DAG carried pause rebind conflicted: runId=" + runId
                        + ", stepName=" + row.getStepName() + ", oldStepId=" + row.getId());
            }
    }

    private static String resumeEventId(long runId, WorkflowRunStepEntity row, String action) {
        return "dag-" + runId + "-" + row.getStepIndex() + "-" + row.getAttemptNo() + "-"
                + row.getReworkNo() + "-resumed-" + action;
    }

    private List<WorkflowRunStepEntity> currentSteps(long runId) {
        WorkflowRunEntity run = runs.selectById(runId);
        return steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, runId)
                .eq(WorkflowRunStepEntity::getReworkNo, run.getCurrentReworkNo())
                .orderByAsc(WorkflowRunStepEntity::getStepIndex));
    }

    private Set<String> affectedReworkNodes(WorkflowGraph graph, String rejectedBy, String rejectTo,
                                            ReworkDecision decision) {
        Set<String> reworkScope = decision == ReworkDecision.FULL_REDO
                ? new LinkedHashSet<>(reworks.affectedNodes(graph, rejectedBy, rejectTo, decision))
                : descendants(graph, rejectTo);
        if (decision == ReworkDecision.TARGETED_FIX) {
            Set<String> pathToApproval = new HashSet<>();
            for (WorkflowStep step : graph.steps()) {
                if (step.name().equals(rejectTo) || reaches(step.name(), rejectedBy, graph)) {
                    pathToApproval.add(step.name());
                }
            }
            reworkScope.retainAll(pathToApproval);
        }
        Set<String> affected = new LinkedHashSet<>(reworkScope);
        affected.add(rejectedBy);
        affected.addAll(descendants(graph, rejectedBy));
        return affected;
    }

    private static Set<String> descendants(WorkflowGraph graph, String start) {
        Set<String> visited = new LinkedHashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(start);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            if (!visited.add(current)) continue;
            for (var edge : graph.edges()) {
                if (edge.from().equals(current)
                        && edge.kind() != com.aiworker.workflow.compiler.ir.EdgeKind.FAILURE) {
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

    private WorkflowRunContext hydrate(long runId, DagRunSnapshot snapshot, WorkflowGraph graph,
                                       List<WorkflowRunStepEntity> rows) {
        WorkflowRunContext context = new WorkflowRunContext(runId, snapshot.workspaceId(),
                snapshot.workflowId(), snapshot.revisionId(), snapshot.inputs());
        for (WorkflowRunStepEntity row : rows) {
            if (!"succeeded".equals(row.getState()) || row.getOutputRef() == null) continue;
            if (row.getStepIndex() == null || row.getStepIndex() < 0 || row.getStepIndex() >= graph.steps().size()) {
                throw new IllegalStateException("Invalid persisted step index: runId=" + row.getRunId()
                        + ", stepIndex=" + row.getStepIndex());
            }
            Object value = "json".equals(row.getOutputContentType())
                    ? payloads.readJson(row.getOutputRef(), Object.class) : payloads.readString(row.getOutputRef());
            context.mergeOutput(graph.steps().get(row.getStepIndex()).outputVar(), value);
        }
        return context;
    }

    private String serializeRoutes(WorkflowGraph graph, String node, Set<String> selected) {
        Map<String, Boolean> targets = new LinkedHashMap<>();
        graph.edges().stream().filter(edge -> edge.from().equals(node))
                .forEach(edge -> targets.putIfAbsent(edge.to(), selected.contains(edge.to())));
        try {
            return mapper.writeValueAsString(Map.of("routes", Map.of(node, selected), "targets", targets));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize resumed DAG routes: node=" + node, e);
        }
    }

    private WorkflowLease toLease(WorkflowRunEntity run) {
        return new WorkflowLease(run.getId(), run.getWorkspaceId(), run.getLeaseOwner(),
                run.getLeaseGeneration(), run.getLeaseExpiresAt());
    }

    private record Settlement(DagRunSnapshot snapshot, WorkflowLease lease, WorkflowResumer.Outcome outcome,
                              WorkflowRunEntity run) {
        static Settlement running(DagRunSnapshot snapshot, WorkflowLease lease) {
            return new Settlement(snapshot, lease, null, null);
        }
        static Settlement failed(WorkflowResumer.Outcome outcome, WorkflowRunEntity run) {
            return new Settlement(null, null, outcome, run);
        }
        static Settlement already(long runId, WorkflowRunEntity run) {
            return new Settlement(null, null, WorkflowResumer.Outcome.alreadyResolved(runId), run);
        }
    }
}
