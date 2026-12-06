package com.aiworker.workflow.runtime;

import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.RunCheckpointMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Set;

/**
 * Deletes run workspaces (and their checkpoints) once the run has been
 * terminal for longer than the retention window. Directories with no run row
 * are treated as orphans and reaped after a grace period based on their
 * mtime. Any per-run failure is logged and skipped so one bad directory does
 * not stall reclaiming the rest.
 */
@Service
public class RunWorkspaceReaper {

    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceReaper.class);
    private static final Set<String> TERMINAL_STATES =
            Set.of("succeeded", "failed", "cancelled", "timed_out");

    private final RunWorkspaceService runWorkspace;
    private final WorkflowRunMapper runs;
    private final RunCheckpointMapper checkpoints;
    private final Clock clock;
    private final Duration retention;
    private final Duration orphanGrace;

    @org.springframework.beans.factory.annotation.Autowired
    public RunWorkspaceReaper(RunWorkspaceService runWorkspace, WorkflowRunMapper runs,
                              RunCheckpointMapper checkpoints,
                              @Value("${aiworker.workflow.run-workspace.retention-hours:168}") long retentionHours,
                              @Value("${aiworker.workflow.run-workspace.orphan-grace-hours:24}") long orphanGraceHours) {
        this(runWorkspace, runs, checkpoints, Clock.systemUTC(), retentionHours, orphanGraceHours);
    }

    RunWorkspaceReaper(RunWorkspaceService runWorkspace, WorkflowRunMapper runs,
                       RunCheckpointMapper checkpoints, Clock clock,
                       long retentionHours, long orphanGraceHours) {
        this.runWorkspace = runWorkspace;
        this.runs = runs;
        this.checkpoints = checkpoints;
        this.clock = clock;
        this.retention = Duration.ofHours(retentionHours);
        this.orphanGrace = Duration.ofHours(orphanGraceHours);
    }

    @Scheduled(fixedDelayString = "${aiworker.workflow.run-workspace.cleanup-interval-ms:3600000}",
            initialDelayString = "${aiworker.workflow.run-workspace.cleanup-initial-delay-ms:3600000}")
    public void scheduledSweep() {
        int removed = sweep();
        if (removed > 0) {
            log.info("run workspace reaper removed {} finished run(s)", removed);
        }
    }

    /** Returns the number of run workspaces deleted in this pass. */
    public int sweep() {
        if (!runWorkspace.enabled()) return 0;
        int removed = 0;
        LocalDateTime cutoff = LocalDateTime.now(clock).minus(retention);
        var orphanCutoff = clock.instant().minus(orphanGrace);
        for (RunWorkspaceService.RunDirRef ref : runWorkspace.listRunDirs()) {
            try {
                if (shouldReap(ref, cutoff, orphanCutoff)) {
                    deleteRunArtifacts(ref);
                    removed++;
                }
            } catch (IOException | RuntimeException e) {
                log.warn("run workspace reaper skipped workspaceId={} runId={}: {}",
                        ref.workspaceId(), ref.runId(), e.getMessage());
            }
        }
        return removed;
    }

    private boolean shouldReap(RunWorkspaceService.RunDirRef ref, LocalDateTime cutoff,
                               java.time.Instant orphanCutoff) throws IOException {
        WorkflowRunEntity run;
        try {
            run = runs.selectById(ref.runId());
        } catch (RuntimeException e) {
            log.warn("run workspace reaper skipped workspaceId={} runId={}: run lookup failed: {}",
                    ref.workspaceId(), ref.runId(), e.getMessage());
            return false;
        }
        if (run == null) {
            return Files.getLastModifiedTime(ref.path()).toInstant().isBefore(orphanCutoff);
        }
        if (run.getWorkspaceId() == null || run.getWorkspaceId() != ref.workspaceId()) {
            return false;
        }
        if (!TERMINAL_STATES.contains(run.getState())) {
            return false;
        }
        if (run.getLeaseExpiresAt() != null && run.getLeaseExpiresAt().isAfter(clock.instant())) {
            return false;
        }
        return run.getCompletedAt() != null && !run.getCompletedAt().isAfter(cutoff);
    }

    private void deleteRunArtifacts(RunWorkspaceService.RunDirRef ref) {
        runWorkspace.deleteCheckpoints(ref.workspaceId(), ref.runId());
        runWorkspace.delete(ref.workspaceId(), ref.runId());
        try {
            checkpoints.delete(new LambdaQueryWrapper<RunCheckpointEntity>()
                    .eq(RunCheckpointEntity::getRunId, ref.runId())
                    .eq(RunCheckpointEntity::getWorkspaceId, ref.workspaceId()));
        } catch (RuntimeException e) {
            log.warn("run workspace reaper could not delete checkpoint rows workspaceId={} runId={}: {}",
                    ref.workspaceId(), ref.runId(), e.getMessage());
        }
    }
}
