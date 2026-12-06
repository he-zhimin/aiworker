package com.aiworker.workflow.runtime;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunEventEntity;
import com.aiworker.workflow.repository.WorkflowRunEventMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class WorkflowEventService {

    private static final Set<String> PAYLOAD_KEYS = Set.of(
            "runtimeVersion", "schemaVersion", "snapshotRef", "nodeKind", "state", "reason",
            "attempt", "rework", "generation", "dispatchKey", "durationMs", "exitCode",
            "outputRef", "errorType", "errorMessage", "retryAfterMs", "triggerEventId", "triggerType",
            "gateId", "gateName", "gateStage", "gateMode", "onFailure", "timedOut", "affected",
            "agentId");
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "prompt", "prompts", "messages", "content", "input", "output", "rawrequest", "rawresponse",
            "apikey", "authorization", "token", "accesstoken", "refreshtoken", "secret",
            "password", "credential", "credentials");

    private final WorkflowRunMapper runs;
    private final WorkflowRunEventMapper events;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Autowired
    public WorkflowEventService(WorkflowRunMapper runs, WorkflowRunEventMapper events, ObjectMapper mapper) {
        this(runs, events, mapper, Clock.systemUTC());
    }

    WorkflowEventService(WorkflowRunMapper runs, WorkflowRunEventMapper events, ObjectMapper mapper, Clock clock) {
        this.runs = runs;
        this.events = events;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public WorkflowEvent append(long runId, long workspaceId, String eventType,
                                String nodeName, Map<String, Object> payload) {
        WorkflowRunEntity run = runs.selectForUpdate(runId, workspaceId);
        requireUnleasedWritable(run, runId, workspaceId);
        return append(runId, workspaceId, UUID.randomUUID().toString().replace("-", ""),
                eventType, nodeName, payload);
    }

    @Transactional
    public WorkflowEvent append(WorkflowLease lease, String eventType, String nodeName,
                                Map<String, Object> payload) {
        return append(lease, UUID.randomUUID().toString().replace("-", ""), eventType, nodeName, payload);
    }

    @Transactional
    public WorkflowEvent appendOnce(WorkflowLease lease, String eventId, String eventType,
                                    String nodeName, Map<String, Object> payload) {
        Map<String, Object> safePayload = validateLeasePayload(lease, payload);
        WorkflowRunEntity run = runs.selectForUpdate(lease.runId(), lease.workspaceId());
        requireLease(run, lease);
        WorkflowRunEventEntity existing = events.selectByEventId(eventId);
        if (existing != null) {
            requireSameRun(existing, lease.runId(), lease.workspaceId());
            return toEvent(existing, readPayload(existing.getPayloadJson()));
        }
        return append(lease, eventId, eventType, nodeName, safePayload);
    }

    private WorkflowEvent append(long runId, long workspaceId, String eventId, String eventType,
                                 String nodeName, Map<String, Object> payload) {
        return append(runId, workspaceId, eventId, eventType, nodeName, payload, null);
    }

    private WorkflowEvent append(WorkflowLease lease, String eventId, String eventType,
                                 String nodeName, Map<String, Object> payload) {
        return append(lease.runId(), lease.workspaceId(), eventId, eventType, nodeName, payload, lease);
    }

    private WorkflowEvent append(long runId, long workspaceId, String eventId, String eventType,
                                 String nodeName, Map<String, Object> payload, WorkflowLease lease) {
        Map<String, Object> safePayload = lease == null ? validatePayload(payload) : validateLeasePayload(lease, payload);
        int updated = lease == null
                ? events.incrementEventSeqForUpdate(runId, workspaceId)
                : events.incrementEventSeqForLease(runId, workspaceId, lease.owner(), lease.generation(), clock.instant());
        if (updated != 1) {
            if (lease != null) {
                throw lost(lease, "append");
            }
            throw new IllegalStateException("workflow run " + runId + " not found in workspace " + workspaceId);
        }
        WorkflowRunEntity run = runs.selectById(runId);
        WorkflowRunEventEntity row = new WorkflowRunEventEntity();
        row.setRunId(runId);
        row.setWorkspaceId(workspaceId);
        row.setEventSeq(run.getEventSeq());
        row.setEventId(eventId);
        row.setEventType(eventType);
        row.setNodeName(nodeName);
        row.setPayloadJson(writePayload(safePayload));
        row.setCreatedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
        events.insert(row);
        return toEvent(row, safePayload);
    }

    @Transactional
    public WorkflowEvent appendOnce(long runId, long workspaceId, String eventId,
                                    String eventType, String nodeName, Map<String, Object> payload) {
        WorkflowRunEntity run = runs.selectForUpdate(runId, workspaceId);
        requireUnleasedWritable(run, runId, workspaceId);
        WorkflowRunEventEntity existing = events.selectByEventId(eventId);
        if (existing != null) {
            requireSameRun(existing, runId, workspaceId);
            return toEvent(existing, readPayload(existing.getPayloadJson()));
        }
        return append(runId, workspaceId, eventId, eventType, nodeName, payload);
    }

    @Transactional
    public WorkflowEvent appendPausedOnce(long runId, long workspaceId, String eventId,
                                          String eventType, String nodeName, Map<String, Object> payload) {
        WorkflowRunEntity run = runs.selectForUpdate(runId, workspaceId);
        if (run == null || !DagRunSnapshotService.RUNTIME_VERSION.equals(run.getRuntimeVersion())
                || !"paused".equals(run.getState())) {
            throw new IllegalStateException("DAG paused event requires a paused run: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
        WorkflowRunEventEntity existing = events.selectByEventId(eventId);
        if (existing != null) {
            requireSameRun(existing, runId, workspaceId);
            return toEvent(existing, readPayload(existing.getPayloadJson()));
        }
        return append(runId, workspaceId, eventId, eventType, nodeName, payload);
    }

    public List<WorkflowEvent> list(long runId, long workspaceId) {
        WorkflowRunEntity run = runs.selectOne(new LambdaQueryWrapper<WorkflowRunEntity>()
                .eq(WorkflowRunEntity::getId, runId)
                .eq(WorkflowRunEntity::getWorkspaceId, workspaceId));
        if (run == null) {
            throw new IllegalStateException("workflow run " + runId + " not found in workspace " + workspaceId);
        }
        return events.selectList(new LambdaQueryWrapper<WorkflowRunEventEntity>()
                        .eq(WorkflowRunEventEntity::getRunId, runId)
                        .eq(WorkflowRunEventEntity::getWorkspaceId, workspaceId)
                        .orderByAsc(WorkflowRunEventEntity::getEventSeq))
                .stream().map(row -> toEvent(row, readPayload(row.getPayloadJson()))).toList();
    }

    private Map<String, Object> validateLeasePayload(WorkflowLease lease, Map<String, Object> payload) {
        Map<String, Object> safePayload = validatePayload(payload);
        Object generation = safePayload.get("generation");
        if (generation != null && (!(generation instanceof Number number)
                || number.longValue() != lease.generation())) {
            throw new IllegalArgumentException("workflow event generation=" + generation
                    + " does not match lease generation=" + lease.generation()
                    + " for runId=" + lease.runId() + ", workspaceId=" + lease.workspaceId());
        }
        return safePayload;
    }

    private void requireUnleasedWritable(WorkflowRunEntity run, long runId, long workspaceId) {
        if (run == null) {
            throw new IllegalStateException("workflow run " + runId + " not found in workspace " + workspaceId);
        }
        if (DagRunSnapshotService.RUNTIME_VERSION.equals(run.getRuntimeVersion())) {
            throw new IllegalStateException("DAG workflow events require a current lease: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
    }

    private void requireSameRun(WorkflowRunEventEntity event, long runId, long workspaceId) {
        if (event.getRunId() != runId || event.getWorkspaceId() != workspaceId) {
            throw new IllegalStateException("workflow event " + event.getEventId()
                    + " already exists outside workflow run " + runId + ", workspaceId=" + workspaceId);
        }
    }

    private void requireLease(WorkflowRunEntity run, WorkflowLease lease) {
        if (run == null || !lease.owner().equals(run.getLeaseOwner())
                || run.getLeaseGeneration() != lease.generation()
                || !"running".equals(run.getState())
                || run.getLeaseExpiresAt() == null || !run.getLeaseExpiresAt().isAfter(clock.instant())) {
            throw lost(lease, "appendOnce");
        }
    }

    private LeaseLostException lost(WorkflowLease lease, String operation) {
        return new LeaseLostException("Workflow lease lost: runId=" + lease.runId()
                + ", workspaceId=" + lease.workspaceId() + ", owner=" + lease.owner()
                + ", generation=" + lease.generation() + ", operation=" + operation);
    }

    private Map<String, Object> validatePayload(Map<String, Object> payload) {
        Map<String, Object> safePayload = payload == null ? Map.of() : Map.copyOf(payload);
        for (String key : safePayload.keySet()) {
            if (!PAYLOAD_KEYS.contains(key)) {
                throw new IllegalArgumentException("workflow event payload key is not allowed: " + key);
            }
        }
        rejectSensitiveValues(safePayload.values());
        return safePayload;
    }

    private void rejectSensitiveValues(Collection<?> values) {
        for (Object value : values) {
            if (value instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String key = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
                    if (SENSITIVE_KEYS.contains(key)) {
                        throw new IllegalArgumentException("workflow event payload contains a sensitive field: " + entry.getKey());
                    }
                    rejectSensitiveValues(List.of(entry.getValue()));
                }
            } else if (value instanceof Collection<?> collection) {
                rejectSensitiveValues(collection);
            }
        }
    }

    private String writePayload(Map<String, Object> payload) {
        try {
            return mapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to serialize workflow event payload", e);
        }
    }

    private Map<String, Object> readPayload(String json) {
        try {
            return mapper.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to deserialize workflow event payload", e);
        }
    }

    private WorkflowEvent toEvent(WorkflowRunEventEntity row, Map<String, Object> payload) {
        return new WorkflowEvent(row.getRunId(), row.getWorkspaceId(), row.getEventSeq(), row.getEventId(),
                row.getEventType(), row.getNodeName(), payload, row.getCreatedAt());
    }
}
