package com.aiworker.trigger.ingest;

import com.aiworker.trigger.model.WorkflowTriggerDispatchEntity;
import com.aiworker.trigger.repository.WorkflowTriggerDispatchMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Clock;

@Service
public class TriggerDispatchDedupService {

    private final WorkflowTriggerDispatchMapper dispatches;
    private final Clock clock = Clock.systemUTC();

    public TriggerDispatchDedupService(WorkflowTriggerDispatchMapper dispatches) {
        this.dispatches = dispatches;
    }

    public DispatchClaim claim(String eventId, long workspaceId, long triggerId) {
        DuplicateKeyException conflict = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            WorkflowTriggerDispatchEntity row = new WorkflowTriggerDispatchEntity();
            row.setEventId(eventId);
            row.setWorkspaceId(workspaceId);
            row.setTriggerId(triggerId);
            row.setState("reserved");
            row.setCreatedAt(clock.instant());
            try {
                dispatches.insert(row);
                return DispatchClaim.NEW;
            } catch (DuplicateKeyException e) {
                conflict = e;
                WorkflowTriggerDispatchEntity existing = dispatches.selectOne(
                        new LambdaQueryWrapper<WorkflowTriggerDispatchEntity>()
                                .eq(WorkflowTriggerDispatchEntity::getEventId, eventId));
                if (existing == null) {
                    if (attempt < 3) continue;
                    throw new IllegalStateException(
                            "trigger claim did not resolve: eventId=" + eventId, conflict);
                }
                if (existing.getWorkspaceId() != workspaceId
                        || existing.getTriggerId() != triggerId) {
                    throw new IllegalStateException("trigger event reused across workspace or trigger: eventId="
                            + eventId + ", requestedWorkspaceId=" + workspaceId
                            + ", requestedTriggerId=" + triggerId
                            + ", existingWorkspaceId=" + existing.getWorkspaceId()
                            + ", existingTriggerId=" + existing.getTriggerId(), conflict);
                }
                if ("released".equals(existing.getState())) {
                    int reclaimed = dispatches.update(null,
                            new LambdaUpdateWrapper<WorkflowTriggerDispatchEntity>()
                                    .eq(WorkflowTriggerDispatchEntity::getId, existing.getId())
                                    .eq(WorkflowTriggerDispatchEntity::getState, "released")
                                    .set(WorkflowTriggerDispatchEntity::getState, "reserved")
                                    .set(WorkflowTriggerDispatchEntity::getCreatedAt, clock.instant())
                                    .set(WorkflowTriggerDispatchEntity::getCompletedAt, null));
                    if (reclaimed == 1) return DispatchClaim.NEW;
                    if (attempt < 3) continue;
                    throw new IllegalStateException(
                            "trigger claim did not resolve: eventId=" + eventId, conflict);
                }
                if ("reserved".equals(existing.getState())
                        || "succeeded".equals(existing.getState())) {
                    return DispatchClaim.DUPLICATE;
                }
                throw new IllegalStateException("trigger dispatch state is invalid: eventId=" + eventId
                        + ", state=" + existing.getState(), conflict);
            }
        }
        throw new IllegalStateException("trigger claim did not resolve: eventId=" + eventId, conflict);
    }

    public void complete(String eventId, long workspaceId) {
        dispatches.update(null, new LambdaUpdateWrapper<WorkflowTriggerDispatchEntity>()
                .eq(WorkflowTriggerDispatchEntity::getEventId, eventId)
                .eq(WorkflowTriggerDispatchEntity::getWorkspaceId, workspaceId)
                .eq(WorkflowTriggerDispatchEntity::getState, "reserved")
                .set(WorkflowTriggerDispatchEntity::getState, "succeeded")
                .set(WorkflowTriggerDispatchEntity::getCompletedAt, clock.instant()));
    }

    public void release(String eventId, long workspaceId) {
        dispatches.update(null, new LambdaUpdateWrapper<WorkflowTriggerDispatchEntity>()
                .eq(WorkflowTriggerDispatchEntity::getEventId, eventId)
                .eq(WorkflowTriggerDispatchEntity::getWorkspaceId, workspaceId)
                .eq(WorkflowTriggerDispatchEntity::getState, "reserved")
                .set(WorkflowTriggerDispatchEntity::getState, "released")
                .set(WorkflowTriggerDispatchEntity::getCompletedAt, clock.instant()));
    }

    public enum DispatchClaim {
        NEW, DUPLICATE
    }
}
