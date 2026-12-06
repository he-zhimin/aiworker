package com.aiworker.runner.service;

import com.aiworker.runner.RunnerLeaseMismatchException;
import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.repository.RunnerTaskMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable queue behind REMOTE workflow nodes. Claim/complete are fenced by
 * {@code runner_id + lease_id}: once a lease expires and the task is re-queued,
 * results from the previous holder are rejected instead of overwriting the
 * current attempt.
 */
@Service
public class RunnerTaskService {

    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_CLAIMED = "claimed";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_SUCCEEDED = "succeeded";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_CANCELLED = "cancelled";
    public static final String STATUS_TIMED_OUT = "timed_out";

    private final RunnerTaskMapper tasks;
    private final Clock clock;
    private final long leaseSeconds;
    private final int maxAttempts;

    @Autowired
    public RunnerTaskService(RunnerTaskMapper tasks,
                             @Value("${aiworker.workflow.remote.lease-seconds:60}") long leaseSeconds,
                             @Value("${aiworker.workflow.remote.max-attempts:3}") int maxAttempts) {
        this(tasks, Clock.systemUTC(), leaseSeconds, maxAttempts);
    }

    RunnerTaskService(RunnerTaskMapper tasks, Clock clock, long leaseSeconds, int maxAttempts) {
        this.tasks = tasks;
        this.clock = clock;
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public RunnerTaskEntity submit(long workspaceId, long runId, String nodeName, int attemptNo, int reworkNo,
                                   long generation, String dispatchKey, String command, int timeoutSeconds) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("remote command is required: runId=" + runId
                    + ", nodeName=" + nodeName);
        }
        if (dispatchKey == null || dispatchKey.isBlank()) {
            throw new IllegalArgumentException("dispatchKey is required: runId=" + runId
                    + ", nodeName=" + nodeName);
        }
        RunnerTaskEntity existing = findByDispatchKey(dispatchKey);
        if (existing != null) {
            return existing;
        }
        Instant now = clock.instant();
        RunnerTaskEntity task = new RunnerTaskEntity();
        task.setWorkspaceId(workspaceId);
        task.setRunId(runId);
        task.setNodeName(nodeName);
        task.setAttemptNo(attemptNo);
        task.setReworkNo(reworkNo);
        task.setGeneration(generation);
        task.setDispatchKey(dispatchKey);
        task.setCommandText(command);
        task.setTimeoutSeconds(Math.max(1, timeoutSeconds));
        task.setStatus(STATUS_QUEUED);
        task.setAttempts(0);
        task.setMaxAttempts(maxAttempts);
        task.setCancelRequested(0);
        task.setCreateTime(now);
        task.setUpdateTime(now);
        try {
            tasks.insert(task);
            return task;
        } catch (DuplicateKeyException race) {
            RunnerTaskEntity winner = findByDispatchKey(dispatchKey);
            if (winner == null) {
                throw race;
            }
            return winner;
        }
    }

    public Optional<RunnerTaskEntity> claim(long runnerId, long workspaceId) {
        for (int i = 0; i < 3; i++) {
            RunnerTaskEntity candidate = tasks.selectNextQueued(workspaceId);
            if (candidate == null) {
                return Optional.empty();
            }
            Instant now = clock.instant();
            Instant expiresAt = now.plusSeconds(leaseSeconds);
            String leaseId = "lease_" + UUID.randomUUID().toString().replace("-", "");
            int updated = tasks.claim(candidate.getId(), runnerId, leaseId, now, expiresAt);
            if (updated == 1) {
                candidate.setStatus(STATUS_CLAIMED);
                candidate.setRunnerId(runnerId);
                candidate.setLeaseId(leaseId);
                candidate.setLeaseExpiresAt(expiresAt);
                candidate.setAttempts((candidate.getAttempts() == null ? 0 : candidate.getAttempts()) + 1);
                candidate.setClaimedAt(now);
                candidate.setStartedAt(now);
                candidate.setUpdateTime(now);
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public Lease heartbeat(long taskId, long runnerId, String leaseId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plusSeconds(leaseSeconds);
        int updated = tasks.extendLease(taskId, runnerId, leaseId, now, expiresAt);
        if (updated == 0) {
            throw stale("heartbeat", taskId, runnerId, leaseId);
        }
        RunnerTaskEntity task = tasks.selectById(taskId);
        boolean cancel = task != null && Integer.valueOf(1).equals(task.getCancelRequested());
        return new Lease(taskId, expiresAt, cancel);
    }

    public RunnerTaskEntity complete(long taskId, long runnerId, String leaseId,
                                     Integer exitCode, String errorMessage) {
        Instant now = clock.instant();
        boolean success = (exitCode != null && exitCode == 0)
                && (errorMessage == null || errorMessage.isBlank());
        String status = success ? STATUS_SUCCEEDED : STATUS_FAILED;
        int updated = tasks.completeFenced(taskId, runnerId, leaseId, status, exitCode, null,
                normalize(errorMessage), now);
        if (updated == 0) {
            throw stale("result", taskId, runnerId, leaseId);
        }
        return tasks.selectById(taskId);
    }

    public boolean cancel(long taskId, String reason) {
        Instant now = clock.instant();
        String message = normalize(reason) == null ? "cancelled" : normalize(reason);
        if (tasks.cancelQueued(taskId, message, now) == 1) {
            return true;
        }
        return tasks.requestCancel(taskId, now) == 1;
    }

    public boolean cancelRun(long runId, String reason) {
        Instant now = clock.instant();
        String message = normalize(reason) == null ? "cancelled" : normalize(reason);
        int queued = tasks.cancelQueuedForRun(runId, message, now);
        int active = tasks.requestCancelForRun(runId, now);
        return queued + active > 0;
    }

    public ExpirySweep expireLeases() {
        Instant now = clock.instant();
        int timedOut = tasks.timeOutExpired(now);
        int requeued = tasks.requeueExpired(now);
        return new ExpirySweep(timedOut, requeued);
    }

    @Scheduled(fixedDelayString = "${aiworker.workflow.remote.expiry-interval-ms:15000}",
            initialDelayString = "${aiworker.workflow.remote.expiry-initial-delay-ms:15000}")
    public void scheduledExpireLeases() {
        expireLeases();
    }

    public RunnerTaskEntity find(long taskId) {
        return tasks.selectById(taskId);
    }

    public RunnerTaskEntity findByDispatchKey(String dispatchKey) {
        return tasks.selectOne(new QueryWrapper<RunnerTaskEntity>()
                .eq("dispatch_key", dispatchKey)
                .last("LIMIT 1"));
    }

    private static RunnerLeaseMismatchException stale(String action, long taskId, long runnerId, String leaseId) {
        return new RunnerLeaseMismatchException("stale runner lease on " + action
                + ": taskId=" + taskId + ", runnerId=" + runnerId + ", leaseId=" + leaseId);
    }

    private static String normalize(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() <= 1000 ? trimmed : trimmed.substring(0, 1000);
    }

    public record Lease(long taskId, Instant leaseExpiresAt, boolean cancelRequested) {
    }

    public record ExpirySweep(int timedOut, int requeued) {
    }
}
