package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowRuntimeRouterTest {

    private final WorkflowParser parser = new WorkflowParser(new ObjectMapper());
    private final WorkflowRuntimeRouter router = new WorkflowRuntimeRouter();

    @Test
    void routesOnlyExplicitlyEnabledV2GraphsToDag() {
        WorkflowGraph v1 = parser.parse("{\"schemaVersion\":\"1.0\",\"steps\":[]}");
        WorkflowGraph v2 = parser.parse("{\"schemaVersion\":\"2.0\",\"steps\":[]}");
        assertFalse(router.shouldUseDag(v1, true));
        assertFalse(router.shouldUseDag(v2, false));
        assertTrue(router.shouldUseDag(v2, true));
    }

    @Test
    void persistedRunsRouteOnlyByDagRuntimeMarker() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        assertFalse(router.shouldUseDag(run));
        run.setRuntimeVersion("dag-v1");
        assertFalse(router.shouldUseDag(run));
        run.setRuntimeVersion("dag-v2");
        assertTrue(router.shouldUseDag(run));
    }
}
