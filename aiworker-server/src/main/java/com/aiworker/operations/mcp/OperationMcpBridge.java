package com.aiworker.operations.mcp;

import cn.hutool.json.JSONUtil;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationCatalogService;
import com.aiworker.operations.OperationDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Component
public class OperationMcpBridge {

    private final OperationCatalogService catalog;
    private final McpJsonMapper mapper;

    public OperationMcpBridge(OperationCatalogService catalog, ObjectMapper objectMapper) {
        this.catalog = catalog;
        this.mapper = new JacksonMcpJsonMapper(objectMapper);
    }

    public List<McpServerFeatures.SyncToolSpecification> toolSpecifications(
            Function<McpTransportContext, OperationCaller> callers) {
        List<OperationDefinition> definitions = catalog.definitions();
        Map<String, String> operationToTool = new LinkedHashMap<>();
        for (OperationDefinition definition : definitions) {
            operationToTool.put(definition.id(), McpToolNames.toolName(definition.id()));
        }
        McpToolNames.unique(operationToTool);

        List<McpServerFeatures.SyncToolSpecification> specs = new ArrayList<>();
        for (OperationDefinition definition : definitions) {
            String toolName = operationToTool.get(definition.id());
            McpSchema.Tool tool = McpSchema.Tool.builder()
                    .name(toolName)
                    .title(definition.title())
                    .description(definition.description() + " | operationId=" + definition.id())
                    .inputSchema(mapper, JSONUtil.toJsonStr(definition.inputSchema()))
                    .build();
            specs.add(McpServerFeatures.SyncToolSpecification.builder()
                    .tool(tool)
                    .callHandler((exchange, request) -> call(definition.id(),
                            exchange.transportContext(), request, callers))
                    .build());
        }
        return specs;
    }

    public McpSchema.CallToolResult call(String operationId, McpTransportContext context,
                                         McpSchema.CallToolRequest request,
                                         Function<McpTransportContext, OperationCaller> callers) {
        try {
            OperationCaller caller = callers.apply(context);
            Object result = catalog.invoke(caller, operationId, request.arguments());
            return McpSchema.CallToolResult.builder()
                    .addTextContent(JSONUtil.toJsonStr(result))
                    .isError(false)
                    .build();
        } catch (aiworkerException e) {
            return McpSchema.CallToolResult.builder()
                    .addTextContent(e.getMessage())
                    .isError(true)
                    .build();
        } catch (RuntimeException e) {
            return McpSchema.CallToolResult.builder()
                    .addTextContent("operation failed: operationId=" + operationId
                            + ", error=" + e.getMessage())
                    .isError(true)
                    .build();
        }
    }
}
