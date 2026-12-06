package com.aiworker.operations.mcp;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class McpToolNamesTest {

    @Test
    void mapsDotsToUnderscores() {
        assertEquals("workflow_run_artifacts_list",
                McpToolNames.toolName("workflow.run.artifacts.list"));
    }

    @Test
    void rejectsCollisions() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> McpToolNames.unique(java.util.Map.of(
                        "workflow.list", "workflow_list",
                        "workflow_list", "workflow_list")));
        assertTrue(e.getMessage().contains("workflow_list"));
    }

    @Test
    void enforcesProtocolNameShape() {
        assertTrue(McpToolNames.toolName("a.b-c_d").matches("[A-Za-z0-9_-]{1,64}"));
        List<String> names = McpToolNames.names(java.util.Map.of("x.y", "x_y"));
        assertEquals(List.of("x_y"), names);
    }
}
