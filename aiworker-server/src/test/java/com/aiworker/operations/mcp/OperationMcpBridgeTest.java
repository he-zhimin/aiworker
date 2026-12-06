package com.aiworker.operations.mcp;

import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationMcpBridgeTest {

    private final OperationCatalogService catalog = mock(OperationCatalogService.class);
    private final OperationMcpBridge bridge = new OperationMcpBridge(catalog, new ObjectMapper());

    @Test
    void buildsOneToolPerDefinitionWithSchemaAndOperationId() {
        when(catalog.definitions()).thenReturn(List.of(
                new OperationDefinition("requirement.list", "List requirements", "desc",
                        "viewer", false, Map.of("type", "object"))));
        List<McpServerFeatures.SyncToolSpecification> specs =
                bridge.toolSpecifications(ctx -> caller());
        assertEquals(1, specs.size());
        assertEquals("requirement_list", specs.get(0).tool().name());
        assertTrue(specs.get(0).tool().description().contains("operationId=requirement.list"));
        assertNotNull(specs.get(0).tool().inputSchema());
    }

    @Test
    void successfulCallReturnsJsonText() {
        when(catalog.definitions()).thenReturn(List.of(def()));
        when(catalog.invoke(any(), eq("requirement.list"), anyMap()))
                .thenReturn(List.of(Map.of("id", 1)));
        McpSchema.CallToolResult result = bridge.call("requirement.list",
                McpTransportContext.create(new HashMap<>()),
                new McpSchema.CallToolRequest("requirement_list", Map.of()),
                ctx -> caller());
        assertFalse(result.isError());
        assertTrue(((McpSchema.TextContent) result.content().get(0)).text().contains("\"id\":1"));
    }

    @Test
    void permissionDenialBecomesErrorResultWithActionableMessage() {
        when(catalog.invoke(any(), eq("workflow.list"), anyMap())).thenThrow(
                new aiworkerException(403, "operation denied: operationId=workflow.list, minRole=admin"));
        McpSchema.CallToolResult result = bridge.call("workflow.list",
                McpTransportContext.create(new HashMap<>()),
                new McpSchema.CallToolRequest("workflow_list", Map.of()),
                ctx -> caller());
        assertTrue(result.isError());
        assertTrue(((McpSchema.TextContent) result.content().get(0)).text()
                .contains("operationId=workflow.list"));
    }

    @Test
    void unauthenticatedCallerBecomesErrorResult() {
        McpSchema.CallToolResult result = bridge.call("requirement.list",
                McpTransportContext.EMPTY,
                new McpSchema.CallToolRequest("requirement_list", Map.of()),
                ctx -> {
                    throw new aiworkerException(401, "authentication required");
                });
        assertTrue(result.isError());
    }

    private static OperationDefinition def() {
        return new OperationDefinition("requirement.list", "List requirements", "desc",
                "viewer", false, Map.of("type", "object"));
    }

    private static OperationCaller caller() {
        return new OperationCaller(9L, 42L, "alice", "user", "mcp-http", null);
    }
}
