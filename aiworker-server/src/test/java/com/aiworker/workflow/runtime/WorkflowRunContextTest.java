package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class WorkflowRunContextTest {

    @Test
    void branchSnapshotPreservesLineage() {
        WorkflowRunContext parent = new WorkflowRunContext(
                10L, 20L, 30L, 40L, Map.of("input", "value"),
                "conversation-1", "parent-run", 50L);

        WorkflowRunContext branch = parent.branchSnapshot();

        assertEquals(10L, branch.runId());
        assertEquals(20L, branch.workspaceId());
        assertEquals("conversation-1", branch.conversationId());
        assertEquals("parent-run", branch.parentRunId());
        assertEquals(50L, branch.agentId());
    }

    @Test
    void legacyConstructorLeavesLineageEmpty() {
        WorkflowRunContext context = new WorkflowRunContext(
                10L, 20L, 30L, 40L, Map.of());

        assertNull(context.conversationId());
        assertNull(context.parentRunId());
        assertNull(context.agentId());
    }
}
