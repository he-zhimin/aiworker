package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;

@Service
public class DagRunSnapshotService {

    public static final String RUNTIME_VERSION = "dag-v2";

    public DagRunSnapshot capture(WorkflowGraph graph, WorkflowRunRequest request, ObjectMapper mapper) {
        try {
            return new DagRunSnapshot(RUNTIME_VERSION, graph.schemaVersion(),
                    mapper.writeValueAsString(graphJson(graph, mapper)), request.inputs(), request.workspaceId(),
                    request.workflowId(), request.revisionId());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to serialize workflow run snapshot", e);
        }
    }

    private static JsonNode graphJson(WorkflowGraph graph, ObjectMapper mapper) {
        ObjectNode json = mapper.valueToTree(graph);
        for (int i = 0; i < graph.steps().size(); i++) {
            ((ObjectNode) json.withArray("steps").get(i).get("mode")).put("type",
                    graph.steps().get(i).mode().typeName());
        }
        return json;
    }

    public String store(DagRunSnapshot snapshot, PayloadStore payloadStore) {
        return payloadStore.storeJson(snapshot.workspaceId(), snapshot);
    }

    public DagRunSnapshot load(WorkflowRunEntity run, PayloadStore payloadStore, ObjectMapper mapper) {
        if (run.getSnapshotRef() == null || run.getSnapshotRef().isBlank()) {
            throw new SnapshotMismatchException("snapshotRef is missing for workflow run " + run.getId());
        }
        DagRunSnapshot snapshot = payloadStore.readJson(run.getSnapshotRef(), DagRunSnapshot.class);
        validate(run, snapshot);
        return snapshot;
    }

    public void validate(WorkflowRunEntity run, DagRunSnapshot snapshot) {
        requireMatch("workspaceId", run.getWorkspaceId(), snapshot.workspaceId());
        requireMatch("workflowId", run.getWorkflowId(), snapshot.workflowId());
        requireMatch("revisionId", run.getRevisionId(), snapshot.revisionId());
        requireMatch("runtimeVersion", run.getRuntimeVersion(), snapshot.runtimeVersion());
    }

    DagRunSnapshot restore(String json, Class<DagRunSnapshot> type, ObjectMapper mapper) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("failed to deserialize workflow run snapshot", e);
        }
    }

    private static void requireMatch(String field, Object actual, Object expected) {
        if (!Objects.equals(actual, expected)) {
            throw new SnapshotMismatchException("snapshot " + field + " mismatch: run=" + actual
                    + ", snapshot=" + expected);
        }
    }
}
