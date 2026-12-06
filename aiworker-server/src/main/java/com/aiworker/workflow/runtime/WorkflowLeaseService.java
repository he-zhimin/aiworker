package com.aiworker.workflow.runtime;

import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Service
public class WorkflowLeaseService {

    private final WorkflowRunMapper runs;
    private final Duration leaseDuration;
    private final Clock clock;

    @Autowired
    public WorkflowLeaseService(WorkflowRunMapper runs,
                                @Value("${aiworker.workflow.dag-runtime.lease-seconds:30}") long leaseSeconds) {
        this(runs, Duration.ofSeconds(leaseSeconds), Clock.systemUTC());
    }

    WorkflowLeaseService(WorkflowRunMapper runs, Duration leaseDuration, Clock clock) {
        if (!leaseSecondsPositive(leaseDuration)) {
            throw new IllegalArgumentException("lease duration must be positive");
        }
        this.runs = runs;
        this.leaseDuration = leaseDuration;
        this.clock = clock;
    }

    @Transactional
    public WorkflowLease acquire(WorkflowRunEntity run, String owner, Instant now) {
        return acquire(run, owner, now, run.getWorkspaceId());
    }

    @Transactional
    public WorkflowLease acquire(WorkflowRunEntity run, String owner, Instant now, long workspaceId) {
        if (run == null || run.getId() == null || owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("run id and lease owner are required");
        }
        WorkflowRunEntity current = runs.selectForUpdate(run.getId(), workspaceId);
        if (current == null) {
            throw new IllegalStateException("Workflow run not found: runId=" + run.getId()
                    + ", workspaceId=" + workspaceId);
        }
        if (!"running".equals(current.getState())) {
            throw new IllegalStateException("Workflow run is not running: runId=" + run.getId()
                    + ", workspaceId=" + workspaceId + ", state=" + current.getState());
        }
        if (current.getLeaseExpiresAt() != null && current.getLeaseExpiresAt().isAfter(now)) {
            if (owner.equals(current.getLeaseOwner())) {
                return toLease(current);
            }
            throw new LeaseBusyException("Workflow lease is busy: runId=" + run.getId()
                    + ", workspaceId=" + workspaceId + ", owner=" + current.getLeaseOwner()
                    + ", expiresAt=" + current.getLeaseExpiresAt() + ", generation=" + current.getLeaseGeneration());
        }
        int updated = runs.claimExpiredLease(run.getId(), workspaceId, owner,
                current.getLeaseGeneration(), now, now.plus(leaseDuration));
        if (updated != 1) {
            throw new LeaseBusyException("Workflow lease claim conflicted: runId=" + run.getId()
                    + ", workspaceId=" + workspaceId + ", expectedGeneration=" + current.getLeaseGeneration());
        }
        return toLease(runs.selectById(run.getId()));
    }

    @Transactional
    public WorkflowLease renew(WorkflowLease lease, Instant now) {
        int updated = runs.renewLease(lease.runId(), lease.workspaceId(), lease.owner(),
                lease.generation(), now, now.plus(leaseDuration));
        if (updated != 1) {
            throw lost(lease, "renew");
        }
        return new WorkflowLease(lease.runId(), lease.workspaceId(), lease.owner(),
                lease.generation(), now.plus(leaseDuration));
    }

    @Transactional
    public void release(WorkflowLease lease) {
        int updated = runs.releaseLease(lease.runId(), lease.workspaceId(), lease.owner(), lease.generation());
        if (updated != 1) {
            throw lost(lease, "release");
        }
    }

    public void requireCurrent(WorkflowLease lease) {
        requireCurrent(lease, clock.instant());
    }

    void requireCurrent(WorkflowLease lease, Instant now) {
        if (!isCurrent(lease, now)) {
            throw lost(lease, "requireCurrent");
        }
    }

    public boolean isCurrent(WorkflowLease lease) {
        return isCurrent(lease, clock.instant());
    }

    boolean isCurrent(WorkflowLease lease, Instant now) {
        WorkflowRunEntity current = runs.selectById(lease.runId());
        return current != null
                && current.getWorkspaceId() == lease.workspaceId()
                && "running".equals(current.getState())
                && lease.owner().equals(current.getLeaseOwner())
                && current.getLeaseGeneration() == lease.generation()
                && current.getLeaseExpiresAt() != null
                && current.getLeaseExpiresAt().isAfter(now);
    }

    private WorkflowLease toLease(WorkflowRunEntity run) {
        return new WorkflowLease(run.getId(), run.getWorkspaceId(), run.getLeaseOwner(),
                run.getLeaseGeneration(), run.getLeaseExpiresAt());
    }

    private LeaseLostException lost(WorkflowLease lease, String operation) {
        return new LeaseLostException("Workflow lease lost: runId=" + lease.runId()
                + ", workspaceId=" + lease.workspaceId() + ", owner=" + lease.owner()
                + ", generation=" + lease.generation() + ", operation=" + operation);
    }

    private static boolean leaseSecondsPositive(Duration duration) {
        return duration != null && !duration.isZero() && !duration.isNegative();
    }
}
