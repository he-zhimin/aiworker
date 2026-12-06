package com.aiworker.workflow.runtime;

import com.aiworker.workflow.artifact.ArtifactViolationException;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.quality.GateDecision;
import com.aiworker.workflow.quality.QualityGateEvaluator;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Service
public class DagWorkflowRunner {
    private static final Logger log = LoggerFactory.getLogger(DagWorkflowRunner.class);
    private final WorkflowRunMapper runs;
    private final WorkflowRunStepMapper steps;
    private final WorkflowDagAttemptMapper attempts;
    private final WorkflowRunPauseMapper pauses;
    private final DagRunSnapshotService snapshots;
    private final WorkflowEventService events;
    private final WorkflowLeaseService leases;
    private final DagScheduler scheduler;
    private final DagNodeAdapterRegistry adapters;
    private final PayloadStore payloads;
    private final ObjectMapper mapper;
    private final WorkflowParser parser;
    private final Clock clock;
    private final Duration leaseDuration;
    private final DagWorkflowStore store;
    private final ApplicationEventPublisher publisher;
    private final RunArtifactService artifacts;
    private final RunWorkspaceService runWorkspace;
    private final RunCheckpointService checkpoints;
    private final QualityGateEvaluator gateEvaluator;
    private final GateReworkCoordinator gateRework;

    public DagWorkflowRunner(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                             WorkflowDagAttemptMapper attempts, WorkflowRunPauseMapper pauses,
                             DagRunSnapshotService snapshots,
                             WorkflowEventService events, WorkflowLeaseService leases,
                             DagScheduler scheduler, DagNodeAdapterRegistry adapters,
                             PayloadStore payloads, ObjectMapper mapper, WorkflowParser parser,
                             DagWorkflowStore store, ApplicationEventPublisher publisher,
                             RunArtifactService artifacts, RunWorkspaceService runWorkspace,
                             RunCheckpointService checkpoints, QualityGateEvaluator gateEvaluator,
                             GateReworkCoordinator gateRework,
                             @Value("${aiworker.workflow.dag-runtime.lease-seconds:30}") long leaseSeconds) {
        this.runs = runs;
        this.steps = steps;
        this.attempts = attempts;
        this.pauses = pauses;
        this.snapshots = snapshots;
        this.events = events;
        this.leases = leases;
        this.scheduler = scheduler;
        this.adapters = adapters;
        this.payloads = payloads;
        this.mapper = mapper;
        this.parser = parser;
        this.clock = Clock.systemUTC();
        this.leaseDuration = Duration.ofSeconds(leaseSeconds);
        this.publisher = publisher;
        this.store = store;
        this.artifacts = artifacts;
        this.runWorkspace = runWorkspace;
        this.checkpoints = checkpoints;
        this.gateEvaluator = gateEvaluator;
        this.gateRework = gateRework;
    }

    public WorkflowRunResult run(WorkflowGraph graph, WorkflowRunRequest request) {
        DagRunSnapshot snapshot = snapshots.capture(graph, request, mapper);
        String snapshotRef = snapshots.store(snapshot, payloads);
        String inputRef = payloads.storeJson(request.workspaceId(), request.inputs());
        DagWorkflowStore.StartedRun started = store.start(request, snapshotRef, inputRef);
        WorkflowLease lease = started.lease();
        boolean completed = false;
        try {
            WorkflowRunResult result = execute(snapshot, lease);
            completed = true;
            return result;
        } finally {
            if (completed) releaseQuietly(lease);
        }
    }

    WorkflowRunResult resume(DagRunSnapshot snapshot, WorkflowLease lease) {
        return execute(snapshot, lease);
    }

    void release(WorkflowLease lease) {
        releaseQuietly(lease);
    }

    WorkflowRunResult execute(DagRunSnapshot snapshot, WorkflowLease lease) {
        WorkflowGraph graph = parser.parse(snapshot.graphJson());
        WorkflowRunEntity run = runs.selectById(lease.runId());
        events.appendOnce(lease, "dag-" + lease.runId() + "-run_started", "run_started", null,
                Map.of("runtimeVersion", DagRunSnapshotService.RUNTIME_VERSION,
                        "schemaVersion", snapshot.schemaVersion(), "snapshotRef", run.getSnapshotRef(),
                        "generation", lease.generation()));
        WorkflowRunContext context = new WorkflowRunContext(lease.runId(), snapshot.workspaceId(),
                snapshot.workflowId(), snapshot.revisionId(), snapshot.inputs());
        Map<String, Set<String>> routes = new HashMap<>();
        Map<String, DagNodeStatus> statuses = restoreCompleted(graph, context, routes);
        Map<String, String> failures = new HashMap<>();
        Thread executionThread = Thread.currentThread();
        ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "dag-heartbeat-" + lease.runId());
            thread.setDaemon(true);
            return thread;
        });
        long interval = Math.max(1, leaseDuration.toSeconds() / 3);
        heartbeat.scheduleAtFixedRate(() -> {
            try {
                leases.renew(lease, clock.instant());
            } catch (RuntimeException e) {
                executionThread.interrupt();
            }
        }, interval, interval, TimeUnit.SECONDS);
        try {
            while (true) {
                leases.requireCurrent(lease);
                WorkflowRunEntity currentRun = runs.selectById(lease.runId());
                if (currentRun != null && currentRun.getCancelRequestedAt() != null) {
                    return store.finish(lease, "cancelled", null,
                            "cancelled by operator: runId=" + lease.runId());
                }
                DagDecision decision = scheduler.decide(graph, statuses, context.outputs(), routes);
                routes.putAll(decision.selectedSuccessors());
                statuses.keySet().removeIf(name -> decision.skipped().contains(name));
                decision.skipped().forEach(name -> statuses.put(name, DagNodeStatus.SKIPPED));
                if (decision.ready().isEmpty()) {
                    if (decision.runSucceeded()) {
                        PublishDecision publish = applyPublishGates(graph, context, statuses, routes, lease);
                        if (publish.failure() != null) {
                            return finish(graph, context, lease, false, publish.failure());
                        }
                        if (publish.paused()) {
                            return new WorkflowRunResult(lease.runId(), "paused", null,
                                    "quality gate awaiting approval before publish");
                        }
                        if (!publish.proceed()) {
                            continue;
                        }
                        return finish(graph, context, lease, true, null);
                    }
                    boolean allTerminal = graph.steps().stream()
                            .allMatch(step -> isTerminal(statuses.get(step.name())));
                    if (allTerminal) {
                        String error = graph.steps().stream()
                                .filter(step -> statuses.get(step.name()) == DagNodeStatus.FAILED)
                                .map(step -> failureMessage(step.name(), failures.get(step.name())))
                                .findFirst()
                                .orElse("DAG completed without a successful path: runId=" + lease.runId());
                        return finish(graph, context, lease, false, error);
                    }
                    if (statuses.containsValue(DagNodeStatus.PAUSED)) {
                        store.pauseRun(lease);
                        return new WorkflowRunResult(lease.runId(), "paused", null,
                                "another DAG approval is still awaiting resolution");
                    }
                    throw new IllegalStateException("DAG scheduler has no ready or terminal nodes: runId="
                            + lease.runId() + ", statuses=" + statuses);
                }
                List<NodeOutcome> outcomes = new ArrayList<>();
                Throwable failure = null;
                try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                    List<java.util.concurrent.Future<NodeOutcome>> futures = new ArrayList<>();
                    for (String name : decision.ready()) {
                        WorkflowStep step = graph.steps().stream().filter(item -> item.name().equals(name))
                                .findFirst().orElseThrow();
                        futures.add(executor.submit(() -> prepareNode(graph, step, context.branchSnapshot(), lease,
                                indexOf(graph, step))));
                    }
                    for (var future : futures) {
                        try {
                            outcomes.add(future.get());
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            failure = e;
                            break;
                        } catch (ExecutionException e) {
                            failure = e.getCause();
                        }
                    }
                }
                if (failure != null) {
                    persistInterruptedBatch(outcomes, lease, failure);
                    if (failure instanceof Error error) throw error;
                    if (failure instanceof RuntimeException runtime) throw runtime;
                    throw new IllegalStateException("DAG node execution failed: runId=" + lease.runId(), failure);
                }
                BatchResult batch = completeBatch(graph, context, statuses, routes, outcomes, lease);
                outcomes.stream()
                        .filter(outcome -> outcome.status() == DagNodeStatus.FAILED)
                        .forEach(outcome -> failures.put(outcome.step().name(),
                                outcome.result().errorMessage()));
                if (batch.failure() != null) {
                    return finish(graph, context, lease, false, batch.failure());
                }
                if (batch.paused()) {
                    return new WorkflowRunResult(lease.runId(), "paused", null,
                            outcomes.stream().filter(outcome -> outcome.status() == DagNodeStatus.PAUSED)
                                    .map(outcome -> outcome.result().outputSummary()).findFirst().orElse(null));
                }
            }
        } finally {
            heartbeat.shutdownNow();
        }
    }

    WorkflowRunResult failForManualReview(WorkflowLease lease) {
        return store.failForManualReview(lease);
    }

    WorkflowRunResult fail(WorkflowLease lease, String error) {
        return store.finish(lease, "failed", null, error);
    }

    private static String failureMessage(String nodeName, String detail) {
        return detail == null || detail.isBlank()
                ? "node '" + nodeName + "' failed"
                : "node '" + nodeName + "' failed: " + detail;
    }

    private NodeOutcome prepareNode(WorkflowGraph graph, WorkflowStep step, WorkflowRunContext context,
                                    WorkflowLease lease, int stepIndex) {
        int reworkNo = runs.selectById(lease.runId()).getCurrentReworkNo();
        int attemptNo = attempts.selectList(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                        .eq(WorkflowDagAttemptEntity::getRunId, lease.runId())
                        .eq(WorkflowDagAttemptEntity::getNodeName, step.name())
                        .eq(WorkflowDagAttemptEntity::getReworkNo, reworkNo))
                .stream().mapToInt(WorkflowDagAttemptEntity::getAttemptNo).max().orElse(0) + 1;
        while (true) {
            leases.requireCurrent(lease);
            DagWorkflowStore.Claim claim = store.claim(lease, step, stepIndex, attemptNo, reworkNo);
            if (claim.existingResult() != null) {
                DagNodeStatus status = claim.existingResult().state() == StepResult.State.SKIPPED
                        ? DagNodeStatus.SKIPPED : DagNodeStatus.SUCCEEDED;
                return new NodeOutcome(step, stepIndex, status, claim.existingResult(), Set.of(),
                        null, 0, true, null);
            }
            long started = System.nanoTime();
            StepResult result;
            try {
                result = adapters.adapter(step.nodeKind()).execute(step, context,
                        new DagExecution(lease, attemptNo, reworkNo, claim.dispatchKey(), step.name()));
            } catch (LeaseLostException e) {
                throw e;
            } catch (RuntimeException e) {
                result = StepResult.failed("node '" + step.name() + "' failed: " + e.getMessage());
            }
            long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            DagNodeStatus status = statusOf(result);
            if (status == DagNodeStatus.SUCCEEDED && step.artifactContract() != null
                    && !step.artifactContract().files().isEmpty()) {
                try {
                    artifacts.collect(lease.runId(), context.workspaceId(), step.name(), attemptNo, reworkNo,
                            runWorkspace.ensure(context.workspaceId(), lease.runId()), step.artifactContract());
                } catch (ArtifactViolationException e) {
                    result = StepResult.failed("artifact contract violated on node '" + step.name()
                            + "': " + e.getMessage());
                    status = DagNodeStatus.FAILED;
                }
            }
            GateDecision gate = null;
            if (status == DagNodeStatus.SUCCEEDED) {
                try {
                    gate = gateEvaluator.evaluate(lease, step, "after_execution");
                } catch (RuntimeException e) {
                    gate = new GateDecision(true, false, "fail",
                            "quality gate evaluation failed on node '" + step.name() + "': " + e.getMessage(),
                            null, null);
                }
                if (gate.blocked() && !gate.requiresHuman()) {
                    result = StepResult.failed(gate.message());
                    status = DagNodeStatus.FAILED;
                }
            }
            if (gate != null && gate.blocked()) {
                return new NodeOutcome(step, stepIndex, status, result, null, claim, duration, false, gate);
            }
            if (status == DagNodeStatus.FAILED && new ReworkPolicyEngine().retry(step, attemptNo - 1)) {
                store.complete(lease, claim, result, duration);
                attemptNo++;
                continue;
            }
            return new NodeOutcome(step, stepIndex, status, result, null, claim, duration, false, null);
        }
    }

    private void persistInterruptedBatch(List<NodeOutcome> outcomes, WorkflowLease lease, Throwable failure) {
        outcomes.sort(java.util.Comparator.comparingInt(NodeOutcome::stepIndex));
        try {
            for (NodeOutcome outcome : outcomes) {
                if (outcome.persisted()) continue;
                if (outcome.status() == DagNodeStatus.PAUSED) {
                    store.pauseAttempt(lease, outcome.claim(), outcome.result(), outcome.durationMs());
                } else {
                    store.complete(lease, outcome.claim(), outcome.result(), outcome.durationMs());
                }
            }
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private BatchResult completeBatch(WorkflowGraph graph, WorkflowRunContext context,
                                      Map<String, DagNodeStatus> statuses, Map<String, Set<String>> routes,
                                      List<NodeOutcome> outcomes, WorkflowLease lease) {
        outcomes.sort(java.util.Comparator.comparingInt(NodeOutcome::stepIndex));
        Map<String, Object> batchOutputs = new LinkedHashMap<>(context.outputs());
        for (NodeOutcome outcome : outcomes) {
            if (outcome.result().state() == StepResult.State.SUCCEEDED
                    && outcome.step().outputVar() != null && !outcome.step().outputVar().isBlank()) {
                batchOutputs.put(outcome.step().outputVar(), outcome.result().outputValue());
            }
        }
        boolean paused = false;
        for (NodeOutcome outcome : outcomes) {
            if (outcome.persisted()) {
                statuses.put(outcome.step().name(), outcome.status());
                routes.put(outcome.step().name(), outcome.routes());
                continue;
            }
            DagNodeStatus status = outcome.status();
            if (status == DagNodeStatus.PAUSED) {
                store.pauseAttempt(lease, outcome.claim(), outcome.result(), outcome.durationMs());
                paused = true;
            } else {
                Set<String> selected = scheduler.selectedSuccessors(graph, outcome.step().name(), status, batchOutputs);
                store.complete(lease, outcome.claim(), outcome.result(), outcome.durationMs(),
                        serializeRoutes(lease.runId(), graph, outcome.step(), selected));
                routes.put(outcome.step().name(), selected);
            }
            statuses.put(outcome.step().name(), status);
            if (outcome.result().state() == StepResult.State.SUCCEEDED) {
                context.mergeOutput(outcome.step().outputVar(), outcome.result().outputValue());
            }
        }
        NodeOutcome gated = outcomes.stream()
                .filter(outcome -> outcome.gate() != null && outcome.gate().blocked())
                .min(java.util.Comparator.comparingInt(NodeOutcome::stepIndex))
                .orElse(null);
        if (gated != null) {
            if (gated.gate().requiresHuman()) {
                return pauseForGate(gated, lease, context);
            }
            BatchResult gateResult = applyGateFailure(graph, context, statuses, routes,
                    gated.step(), gated.gate(), lease);
            return gateResult != null ? gateResult : BatchResult.continueLoop();
        }
        if (paused) {
            store.pauseRun(lease);
            checkpointQuietly(lease, context.workspaceId(), "pause");
            return BatchResult.pausedRun();
        }
        if (checkpoints.checkpointOnNode()) {
            checkpointQuietly(lease, context.workspaceId(), "batch");
        }
        return BatchResult.continueLoop();
    }

    /**
     * A manual gate pauses the run right after the gated node was persisted as
     * succeeded; the real approval decision arrives through the resume
     * endpoint and is settled by {@link DagWorkflowResumer}.
     */
    private BatchResult pauseForGate(NodeOutcome gated, WorkflowLease lease, WorkflowRunContext context) {
        DagWorkflowStore.Claim claim = gated.claim();
        if (claim == null || claim.stepId() == null) {
            return BatchResult.failed("manual gate cannot pause without a persisted step: runId="
                    + lease.runId() + ", stepName=" + gated.step().name()
                    + ", gateName=" + gated.gate().gateName());
        }
        openGatePause(lease, claim.stepId(), claim.attemptNo(), claim.reworkNo(),
                "await_gate", gated.gate(), context);
        return BatchResult.pausedRun();
    }

    private void openGatePause(WorkflowLease lease, long stepId, Integer attemptNo, Integer reworkNo,
                               String pauseKind, GateDecision gate, WorkflowRunContext context) {
        WorkflowRunPauseEntity pause = new WorkflowRunPauseEntity();
        pause.setRunId(lease.runId());
        pause.setStepId(stepId);
        pause.setPauseKind(pauseKind);
        pause.setGateId(gate.gateId());
        pause.setGateName(gate.gateName());
        pause.setPauseToken(UUID.randomUUID().toString());
        pause.setPausedAt(java.time.LocalDateTime.ofInstant(clock.instant(), clock.getZone()));
        pause.setAttemptNo(attemptNo);
        pause.setReworkNo(reworkNo);
        pauses.insert(pause);
        store.pauseRun(lease);
        checkpointQuietly(lease, context.workspaceId(), "gate_pause");
    }

    /**
     * Evaluates {@code before_publish} gates once every node is done. Only
     * agents that actually succeeded a node in the current rework participate,
     * so an unused agent's gate cannot fail an unrelated run.
     */
    private PublishDecision applyPublishGates(WorkflowGraph graph, WorkflowRunContext context,
                                              Map<String, DagNodeStatus> statuses,
                                              Map<String, Set<String>> routes, WorkflowLease lease) {
        int reworkNo = runs.selectById(lease.runId()).getCurrentReworkNo();
        List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, lease.runId())
                .eq(WorkflowRunStepEntity::getReworkNo, reworkNo)
                .orderByAsc(WorkflowRunStepEntity::getStepIndex));
        Map<Long, WorkflowRunStepEntity> anchors = new LinkedHashMap<>();
        for (WorkflowRunStepEntity row : rows) {
            if (!"succeeded".equals(row.getState()) || row.getAgentId() == null
                    || row.getStepIndex() == null) continue;
            anchors.put(row.getAgentId(), row);
        }
        for (WorkflowRunStepEntity anchor : anchors.values()) {
            if (anchor.getStepIndex() < 0 || anchor.getStepIndex() >= graph.steps().size()) continue;
            WorkflowStep step = graph.steps().get(anchor.getStepIndex());
            GateDecision gate;
            try {
                gate = gateEvaluator.evaluate(lease, step, "before_publish");
            } catch (RuntimeException e) {
                gate = new GateDecision(true, false, "fail",
                        "quality gate evaluation failed before publish for step '" + step.name()
                                + "': " + e.getMessage(), null, null);
            }
            if (!gate.blocked()) continue;
            if (gate.requiresHuman()) {
                // Approval already settled for this (run, gate, rework) generation:
                // re-evaluating every pass would reopen the same pause row forever.
                if (publishGateApproved(lease.runId(), gate, anchor.getReworkNo())) continue;
                openGatePause(lease, anchor.getId(), anchor.getAttemptNo(), anchor.getReworkNo(),
                        "await_gate_publish", gate, context);
                return new PublishDecision(false, true, null);
            }
            BatchResult failed = applyGateFailure(graph, context, statuses, routes, step, gate, lease);
            if (failed == null) {
                return new PublishDecision(false, false, null);
            }
            return new PublishDecision(false, failed.paused(), failed.failure());
        }
        return new PublishDecision(true, false, null);
    }

    private boolean publishGateApproved(long runId, GateDecision gate, Integer reworkNo) {
        LambdaQueryWrapper<WorkflowRunPauseEntity> query = new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .eq(WorkflowRunPauseEntity::getPauseKind, "await_gate_publish")
                .eq(WorkflowRunPauseEntity::getResumeOutcome, "approved")
                .isNotNull(WorkflowRunPauseEntity::getResumedAt);
        if (gate.gateId() != null) {
            query.eq(WorkflowRunPauseEntity::getGateId, gate.gateId());
        } else {
            query.eq(WorkflowRunPauseEntity::getGateName, gate.gateName());
        }
        if (reworkNo == null) {
            query.isNull(WorkflowRunPauseEntity::getReworkNo);
        } else {
            query.eq(WorkflowRunPauseEntity::getReworkNo, reworkNo);
        }
        return pauses.selectCount(query) > 0;
    }

    /**
     * Returns null when a rework was opened (the caller continues the main
     * loop), or a terminal failure when the policy fails / the budget is
     * exhausted.
     */
    private BatchResult applyGateFailure(WorkflowGraph graph, WorkflowRunContext context,
                                         Map<String, DagNodeStatus> statuses, Map<String, Set<String>> routes,
                                         WorkflowStep step, GateDecision gate, WorkflowLease lease) {
        if (gate.requiresHuman()) {
            return BatchResult.failed(gate.message());
        }
        String policy = gate.onFailure() == null ? "fail" : gate.onFailure();
        if (!"loop".equals(policy) && !"reject".equals(policy)) {
            return BatchResult.failed(gate.message());
        }
        String target = "loop".equals(policy) ? step.name() : step.rejectTo();
        if (target == null || target.isBlank()) {
            return BatchResult.failed("quality gate reject requires rejectTo: runId=" + lease.runId()
                    + ", stepName=" + step.name() + ", gateName=" + gate.gateName());
        }
        int reworkNo;
        try {
            List<WorkflowRunStepEntity> current = steps.selectList(
                    new LambdaQueryWrapper<WorkflowRunStepEntity>()
                            .eq(WorkflowRunStepEntity::getRunId, lease.runId())
                            .eq(WorkflowRunStepEntity::getReworkNo,
                                    runs.selectById(lease.runId()).getCurrentReworkNo())
                            .orderByAsc(WorkflowRunStepEntity::getStepIndex));
            reworkNo = gateRework.begin(lease, graph, step, target, gate.gateId(), gate.gateName(),
                    current, context, statuses, routes);
        } catch (RuntimeException e) {
            if (e instanceof LeaseLostException lost) throw lost;
            return BatchResult.failed("quality gate rework failed: runId=" + lease.runId()
                    + ", stepName=" + step.name() + ", gateName=" + gate.gateName()
                    + ", error=" + e.getMessage());
        }
        if (reworkNo < 0) {
            int max = step.maxReworks() == null ? 1 : step.maxReworks();
            return BatchResult.failed("quality gate reworks_exhausted: runId=" + lease.runId()
                    + ", stepName=" + step.name() + ", gateName=" + gate.gateName()
                    + ", maxReworks=" + max);
        }
        return null;
    }

    /** Checkpoints are auxiliary: a failure must not turn a pause/batch into a run failure. */
    private void checkpointQuietly(WorkflowLease lease, long workspaceId, String label) {
        try {
            checkpoints.create(lease.runId(), workspaceId, label);
        } catch (RuntimeException first) {
            // Approval-only runs may never touch the workspace, so there is
            // nothing to copy yet. Capture the freshly created empty dir so a
            // resume still has a checkpoint to restore from.
            try {
                runWorkspace.ensure(workspaceId, lease.runId());
                checkpoints.create(lease.runId(), workspaceId, label);
            } catch (RuntimeException retry) {
                log.warn("checkpoint skipped for runId={} label={}: {} / {}", lease.runId(), label,
                        first.getMessage(), retry.getMessage());
            }
        }
    }

    private WorkflowRunResult finish(WorkflowGraph graph, WorkflowRunContext context, WorkflowLease lease,
                                     boolean succeeded, String error) {
        String finalRef = null;
        if (succeeded) {
            List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                    .eq(WorkflowRunStepEntity::getRunId, lease.runId())
                    .eq(WorkflowRunStepEntity::getReworkNo, runs.selectById(lease.runId()).getCurrentReworkNo())
                    .orderByAsc(WorkflowRunStepEntity::getStepIndex));
            for (WorkflowRunStepEntity row : rows) {
                if (row.getOutputRef() != null) finalRef = row.getOutputRef();
            }
        }
        String state = succeeded ? "succeeded" : "failed";
        WorkflowRunResult result = store.finish(lease, state, finalRef, error);
        try {
            publisher.publishEvent(new WorkflowCompletionEvent(lease.runId(), context.workflowId(),
                    context.revisionId(), context.workspaceId(), state, finalRef, error));
        } catch (RuntimeException ignored) {
        }
        return result;
    }

    private Map<String, DagNodeStatus> restoreCompleted(WorkflowGraph graph, WorkflowRunContext context,
                                                         Map<String, Set<String>> routes) {
        Map<String, DagNodeStatus> statuses = new HashMap<>();
        List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, context.runId())
                .eq(WorkflowRunStepEntity::getReworkNo, runs.selectById(context.runId()).getCurrentReworkNo())
                .orderByAsc(WorkflowRunStepEntity::getStepIndex));
        for (WorkflowRunStepEntity row : rows) {
            if (row.getState() == null || !Set.of("succeeded", "failed", "skipped", "paused").contains(row.getState())) {
                throw new DagRouteStateException("invalid persisted step state: runId=" + row.getRunId()
                        + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex()
                        + ", state=" + row.getState());
            }
            WorkflowStep persistedStep = parsedStep(graph, row.getStepIndex());
            if (persistedStep == null || !persistedStep.name().equals(row.getStepName())) {
                throw new DagRouteStateException("persisted step identity mismatch: runId=" + row.getRunId()
                        + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex());
            }
            if ("succeeded".equals(row.getState())
                    && (row.getOutputRef() == null || row.getOutputRef().isBlank())) {
                throw new DagRouteStateException("persisted output missing: runId=" + row.getRunId()
                        + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex());
            }
            if (row.getRoutesJson() != null && !row.getRoutesJson().isBlank()) {
                restoreRoutes(graph, row, routes);
            } else if (("succeeded".equals(row.getState())
                    || "failed".equals(row.getState()) && isFinalFailure(graph, row))
                    && hasConditionalOutgoing(graph, row.getStepName())) {
                throw new DagRouteStateException("persisted route missing: runId=" + row.getRunId()
                        + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex());
            }
            if ("paused".equals(row.getState())) {
                statuses.put(row.getStepName(), DagNodeStatus.PAUSED);
            } else if ("skipped".equals(row.getState())) {
                statuses.put(row.getStepName(), DagNodeStatus.SKIPPED);
            } else if ("failed".equals(row.getState())) {
                WorkflowStep step = parsedStep(graph, row.getStepIndex());
                int maxAttempts = step.maxAttempts() == null ? 1 : step.maxAttempts();
                if (row.getAttemptNo() != null && row.getAttemptNo() >= maxAttempts) {
                    statuses.put(row.getStepName(), DagNodeStatus.FAILED);
                }
            } else {
                try {
                    Object value = "json".equals(row.getOutputContentType())
                            ? payloads.readJson(row.getOutputRef(), Object.class)
                            : payloads.readString(row.getOutputRef());
                    context.mergeOutput(outputVar(graph, row.getStepIndex()), value);
                    statuses.put(row.getStepName(), DagNodeStatus.SUCCEEDED);
                } catch (PayloadStore.PayloadStoreException e) {
                    throw new DagRouteStateException("persisted output unreadable: runId=" + row.getRunId()
                            + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex()
                            + ", outputRef=" + row.getOutputRef(), e);
                }
            }
        }
        return statuses;
    }

    private void restoreRoutes(WorkflowGraph graph, WorkflowRunStepEntity row, Map<String, Set<String>> routes) {
        try {
            PersistedRoutes persisted = mapper.readValue(row.getRoutesJson(), PersistedRoutes.class);
            Map<String, Set<String>> routeMap = persisted == null ? null : persisted.routes();
            if (routeMap == null || !routeMap.keySet().equals(Set.of(row.getStepName()))) {
                throw new DagRouteStateException("route owner mismatch: runId=" + row.getRunId()
                        + ", stepName=" + row.getStepName() + ", routes="
                        + (routeMap == null ? null : routeMap.keySet()));
            }
            Set<String> targets = routeMap.get(row.getStepName());
            Map<String, Boolean> decisions = persisted.targets();
            WorkflowStep step = parsedStep(graph, row.getStepIndex());
            boolean valid = targets != null && !targets.contains(null)
                    && step != null && step.name().equals(row.getStepName());
            if (valid) {
                boolean finalFailure = "failed".equals(row.getState()) && isFinalFailure(graph, row);
                List<WorkflowEdge> outgoing = graph.edges().stream()
                        .filter(edge -> edge.from().equals(row.getStepName())).toList();
                Set<String> outgoingTargets = new java.util.HashSet<>();
                outgoing.forEach(edge -> outgoingTargets.add(edge.to()));
                valid = decisions != null && decisions.keySet().equals(outgoingTargets)
                        && decisions.values().stream().allMatch(value -> value != null);
                if (valid) {
                    Set<String> decisionTargets = decisions.entrySet().stream()
                            .filter(entry -> entry.getValue())
                            .map(Map.Entry::getKey)
                            .collect(java.util.stream.Collectors.toSet());
                    if (!targets.equals(decisionTargets)) {
                        throw new DagRouteStateException("route decision mismatch: runId=" + row.getRunId()
                                + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex()
                                + ", state=" + row.getState() + ", targets=" + targets
                                + ", decisions=" + decisions);
                    }
                }
                valid = valid && targets.stream().allMatch(to -> outgoing.stream()
                        .anyMatch(edge -> edge.to().equals(to) && allowedRoute(row.getState(), finalFailure, edge.kind())));
                if (valid && "succeeded".equals(row.getState())) {
                    valid = outgoing.stream().filter(edge -> edge.kind() == EdgeKind.SUCCESS)
                            .allMatch(edge -> targets.contains(edge.to()));
                }
                if (valid && finalFailure) {
                    valid = outgoing.stream().filter(edge -> edge.kind() == EdgeKind.FAILURE)
                            .allMatch(edge -> targets.contains(edge.to()));
                }
            }
            if (!valid) throw new DagRouteStateException("invalid persisted route: runId=" + row.getRunId()
                    + ", stepName=" + row.getStepName() + ", stepIndex=" + row.getStepIndex()
                    + ", state=" + row.getState() + ", targets=" + targets);
            routes.put(row.getStepName(), Set.copyOf(targets));
        } catch (JsonProcessingException e) {
            throw new DagRouteStateException("invalid persisted routes: runId=" + row.getRunId()
                    + ", stepName=" + row.getStepName(), e);
        }
    }

    private static boolean allowedRoute(String state, boolean finalFailure, EdgeKind kind) {
        if ("succeeded".equals(state)) return kind == EdgeKind.SUCCESS || kind == EdgeKind.CONDITIONAL;
        return "failed".equals(state) && finalFailure && kind == EdgeKind.FAILURE;
    }

    private static boolean isFinalFailure(WorkflowGraph graph, WorkflowRunStepEntity row) {
        WorkflowStep step = parsedStep(graph, row.getStepIndex());
        int maxAttempts = step.maxAttempts() == null ? 1 : step.maxAttempts();
        return row.getAttemptNo() != null && row.getAttemptNo() >= maxAttempts;
    }

    private static boolean hasConditionalOutgoing(WorkflowGraph graph, String nodeName) {
        return graph.edges().stream().anyMatch(edge -> edge.from().equals(nodeName)
                && edge.kind() == com.aiworker.workflow.compiler.ir.EdgeKind.CONDITIONAL);
    }

    private String serializeRoutes(long runId, WorkflowGraph graph, WorkflowStep step, Set<String> selected) {
        Map<String, Boolean> targets = new LinkedHashMap<>();
        graph.edges().stream().filter(edge -> edge.from().equals(step.name()))
                .forEach(edge -> targets.putIfAbsent(edge.to(), selected.contains(edge.to())));
        try {
            return mapper.writeValueAsString(new PersistedRoutes(Map.of(step.name(), selected), targets));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize DAG routes: runId=" + runId, e);
        }
    }

    private static DagNodeStatus statusOf(StepResult result) {
        return switch (result.state()) {
            case SUCCEEDED -> DagNodeStatus.SUCCEEDED;
            case SKIPPED -> DagNodeStatus.SKIPPED;
            case FAILED -> DagNodeStatus.FAILED;
            case PAUSED -> DagNodeStatus.PAUSED;
        };
    }

    private static WorkflowStep parsedStep(WorkflowGraph graph, int stepIndex) {
        return stepIndex < 0 || stepIndex >= graph.steps().size() ? null : graph.steps().get(stepIndex);
    }

    private static String outputVar(WorkflowGraph graph, int stepIndex) {
        WorkflowStep step = parsedStep(graph, stepIndex);
        return step == null ? null : step.outputVar();
    }

    private void releaseQuietly(WorkflowLease lease) {
        if (!leases.isCurrent(lease)) return;
        try {
            leases.release(lease);
        } catch (RuntimeException ignored) {
        }
    }

    public static String dispatchKey(long runId, String nodeName, int attemptNo, int reworkNo) {
        return runId + ":" + nodeName + ":" + attemptNo + ":" + reworkNo;
    }

    private static int indexOf(WorkflowGraph graph, WorkflowStep step) {
        for (int i = 0; i < graph.steps().size(); i++) {
            if (graph.steps().get(i).name().equals(step.name())) return i;
        }
        throw new IllegalArgumentException("node not found: " + step.name());
    }

    private static boolean isTerminal(DagNodeStatus status) {
        return status == DagNodeStatus.SUCCEEDED || status == DagNodeStatus.SKIPPED
                || status == DagNodeStatus.FAILED;
    }

    private record PersistedRoutes(Map<String, Set<String>> routes, Map<String, Boolean> targets) {
    }

    private record NodeOutcome(WorkflowStep step, int stepIndex, DagNodeStatus status, StepResult result,
                               Set<String> routes, DagWorkflowStore.Claim claim, long durationMs,
                               boolean persisted, GateDecision gate) {
    }

    private record BatchResult(boolean paused, String failure) {
        static BatchResult continueLoop() { return new BatchResult(false, null); }
        static BatchResult pausedRun() { return new BatchResult(true, null); }
        static BatchResult failed(String failure) { return new BatchResult(false, failure); }
    }

    /** {@code proceed} = finish the run; {@code paused} = gate pause opened; {@code failure} = run failed. */
    private record PublishDecision(boolean proceed, boolean paused, String failure) {
    }
}
