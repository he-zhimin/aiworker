package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DagRunSnapshotServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final WorkflowParser parser = new WorkflowParser(mapper);
    private final DagRunSnapshotService service = new DagRunSnapshotService();

    @Test
    void snapshotRoundTripsInputsAndRejectsMismatchedIdentity() throws Exception {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"script","command":"echo a"}},
                 {"name":"b","mode":{"type":"script","command":"echo b"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"}]}
                """);
        Map<String, Object> inputs = new HashMap<>();
        inputs.put("id", "x");
        DagRunSnapshot snapshot = service.capture(graph,
                new WorkflowRunRequest(7L, 8L, 99L, "manual", inputs), mapper);
        inputs.put("id", "changed");
        DagRunSnapshot restored = service.restore(mapper.writeValueAsString(snapshot), DagRunSnapshot.class, mapper);
        assertEquals(Map.of("id", "x"), restored.inputs());
        assertEquals("2.0", restored.schemaVersion());
        assertEquals("dag-v2", restored.runtimeVersion());
        assertEquals(graph.steps().size(), mapper.readTree(restored.graphJson()).get("steps").size());
        assertEquals(graph, parser.parse(restored.graphJson()));

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkspaceId(99L);
        run.setWorkflowId(7L);
        run.setRevisionId(8L);
        run.setRuntimeVersion("dag-v2");
        service.validate(run, restored);

        run.setWorkspaceId(100L);
        SnapshotMismatchException error = assertThrows(SnapshotMismatchException.class,
                () -> service.validate(run, restored));
        assertTrue(error.getMessage().contains("workspaceId"));
        assertTrue(error.getMessage().contains("99"));
        assertTrue(error.getMessage().contains("100"));
        assertFalse(error.getMessage().contains("changed"));
    }

    @Test
    void snapshotWithStringifiedLongsStillParses() throws Exception {
        ObjectMapper appLike = new ObjectMapper();
        SimpleModule longAsString = new SimpleModule();
        longAsString.addSerializer(Long.class, ToStringSerializer.instance);
        longAsString.addSerializer(Long.TYPE, ToStringSerializer.instance);
        appLike.registerModule(longAsString);
        WorkflowParser appParser = new WorkflowParser(appLike);
        WorkflowGraph graph = appParser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"agent"},
                 "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":65536,
                   "files":[{"path":"out/report.md"}]}}],
                 "edges":[]}
                """);

        DagRunSnapshot snapshot = service.capture(graph,
                new WorkflowRunRequest(7L, 8L, 99L, "manual", Map.of()), appLike);

        assertTrue(snapshot.graphJson().contains("\"maxBytes\":\"65536\""));
        assertEquals(graph, appParser.parse(snapshot.graphJson()));
    }

    @Test
    void storesAndLoadsSnapshotByUri() throws Exception {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"script","command":"echo a"}}],
                 "edges":[{"from":"a","to":"a","kind":"conditional","expression":"true"}]}
                """);
        DagRunSnapshot snapshot = service.capture(graph,
                new WorkflowRunRequest(7L, 8L, 99L, "manual", Map.of()), mapper);
        PayloadStore store = mock(PayloadStore.class);
        when(store.storeJson(eq(99L), any())).thenReturn("mwf://99/snapshot");
        assertEquals("mwf://99/snapshot", service.store(snapshot, store));

        when(store.readJson("mwf://99/snapshot", DagRunSnapshot.class)).thenReturn(snapshot);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkspaceId(99L);
        run.setWorkflowId(7L);
        run.setRevisionId(8L);
        run.setRuntimeVersion("dag-v2");
        run.setSnapshotRef("mwf://99/snapshot");
        assertEquals(snapshot, service.load(run, store, mapper));
    }

    @Test
    void rejectsMissingSnapshotAndWrongRuntime() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        assertThrows(SnapshotMismatchException.class, () -> service.load(run, mock(PayloadStore.class), mapper));
        DagRunSnapshot snapshot = new DagRunSnapshot("dag-v2", "2.0", "{}", Map.of(), 99L, 7L, 8L);
        run.setWorkspaceId(99L);
        run.setWorkflowId(7L);
        run.setRevisionId(8L);
        run.setRuntimeVersion("dag-v1");
        SnapshotMismatchException error = assertThrows(SnapshotMismatchException.class,
                () -> service.validate(run, snapshot));
        assertTrue(error.getMessage().contains("runtimeVersion"));
    }
}
