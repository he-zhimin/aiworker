package com.aiworker.workflow.runtime;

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
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class DagRecoveryService {
    private final DagWorkflowRunner runner;
    private final WorkflowRunMapper runs;
    private final WorkflowLeaseService leases;
    private final WorkflowDagAttemptMapper attempts;
    private final WorkflowRunStepMapper steps;
    private final WorkflowRunPauseMapper pauses;
    private final DagRunSnapshotService snapshots;
    private final PayloadStore payloads;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final int batchSize;

    @Autowired
    public DagRecoveryService(DagWorkflowRunner runner, WorkflowRunMapper runs,
                              WorkflowLeaseService leases, WorkflowDagAttemptMapper attempts,
                              WorkflowRunStepMapper steps, WorkflowRunPauseMapper pauses,
                              DagRunSnapshotService snapshots, PayloadStore payloads,
                              ObjectMapper mapper,
                              @Value("${aiworker.workflow.dag-runtime.recovery-batch-size:50}") int batchSize) {
        this(runner, runs, leases, attempts, steps, pauses, snapshots, payloads, mapper, batchSize, Clock.systemUTC());
    }

    DagRecoveryService(DagWorkflowRunner runner, WorkflowRunMapper runs,
                       WorkflowLeaseService leases, WorkflowDagAttemptMapper attempts,
                       WorkflowRunStepMapper steps, WorkflowRunPauseMapper pauses,
                       DagRunSnapshotService snapshots, PayloadStore payloads,
                       ObjectMapper mapper, int batchSize, Clock clock) {
        this.runner = runner;
        this.runs = runs;
        this.leases = leases;
        this.attempts = attempts;
        this.steps = steps;
        this.pauses = pauses;
        this.snapshots = snapshots;
        this.payloads = payloads;
        this.mapper = mapper;
        this.batchSize = batchSize;
        this.clock = clock;
    }

    @Scheduled(
            fixedDelayString = "${aiworker.workflow.dag-runtime.recovery-interval-ms:5000}",
            initialDelayString = "${aiworker.workflow.dag-runtime.recovery-initial-delay-ms:5000}")
    public void scheduledRecovery() {
        try {
            recoverExpiredRuns();
        } catch (RuntimeException e) {
            log.error("DAG recovery batch failed", e);
        }
    }

    public int recoverExpiredRuns() {
        int recovered = 0;
        for (WorkflowRunEntity run : runs.selectExpiredRunning(clock.instant(), batchSize)) {
            WorkflowLease lease;
            try {
                lease = leases.acquire(run,
                        "recovery-" + run.getId() + "-" + UUID.randomUUID(), clock.instant());
            } catch (IllegalStateException e) {
                log.debug("Skipping DAG run after lease race: runId={}", run.getId(), e);
                continue;
            }
            boolean completed = false;
            try {
                Long unconfirmed = attempts.selectCount(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                        .eq(WorkflowDagAttemptEntity::getRunId, run.getId())
                        .in(WorkflowDagAttemptEntity::getState, "dispatched", "running"));
                if (unconfirmed != null && unconfirmed > 0 || !pausedAttemptsHaveOpenPause(run)) {
                    runner.failForManualReview(lease);
                } else {
                    DagRunSnapshot snapshot = snapshots.load(run, payloads, mapper);
                    runner.execute(snapshot, lease);
                }
                completed = true;
            } catch (SnapshotMismatchException | DagRouteStateException e) {
                try {
                    runner.fail(lease, e.getMessage());
                    completed = true;
                } catch (RuntimeException failure) {
                    log.error("Failed to terminate invalid DAG run: runId={}", run.getId(), failure);
                    deferRetry(run, lease);
                }
            } catch (RuntimeException e) {
                log.error("DAG run recovery failed: runId={}", run.getId(), e);
                deferRetry(run, lease);
            } finally {
                if (completed) {
                    try {
                        if (leases.isCurrent(lease)) leases.release(lease);
                    } catch (RuntimeException e) {
                        log.warn("Failed to release DAG recovery lease: runId={}", run.getId(), e);
                    }
                }
            }
            if (completed) recovered++;
        }
        return recovered;
    }

    private boolean pausedAttemptsHaveOpenPause(WorkflowRunEntity run) {
        List<WorkflowDagAttemptEntity> paused = attempts.selectList(new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                .eq(WorkflowDagAttemptEntity::getRunId, run.getId())
                .eq(WorkflowDagAttemptEntity::getState, "paused"));
        for (WorkflowDagAttemptEntity attempt : paused) {
            List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                    .eq(WorkflowRunStepEntity::getRunId, run.getId())
                    .eq(WorkflowRunStepEntity::getStepName, attempt.getNodeName())
                    .eq(WorkflowRunStepEntity::getAttemptNo, attempt.getAttemptNo())
                    .eq(WorkflowRunStepEntity::getState, "paused"));
            boolean open = rows.stream().anyMatch(row -> pauses.selectCount(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                    .eq(WorkflowRunPauseEntity::getRunId, run.getId())
                    .eq(WorkflowRunPauseEntity::getStepId, row.getId())
                    .eq(WorkflowRunPauseEntity::getAttemptNo, attempt.getAttemptNo())
                    .isNull(WorkflowRunPauseEntity::getResumedAt)) > 0);
            if (!open) return false;
        }
        return true;
    }

    private void deferRetry(WorkflowRunEntity run, WorkflowLease lease) {
        try {
            if (leases.isCurrent(lease)) leases.renew(lease, clock.instant());
        } catch (RuntimeException e) {
            log.warn("Failed to defer DAG recovery retry: runId={}", run.getId(), e);
        }
    }
}
