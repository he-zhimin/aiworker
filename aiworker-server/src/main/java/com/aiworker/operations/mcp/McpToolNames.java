package com.aiworker.operations.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class McpToolNames {

    private static final Pattern INVALID = Pattern.compile("[^A-Za-z0-9_-]");

    private McpToolNames() {
    }

    public static String toolName(String operationId) {
        String name = INVALID.matcher(operationId == null ? "" : operationId).replaceAll("_");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("operation id yields an empty MCP tool name");
        }
        return name.length() <= 64 ? name : name.substring(0, 64);
    }

    public static List<String> names(Map<String, String> operationToTool) {
        return new ArrayList<>(unique(operationToTool).values());
    }

    public static Map<String, String> unique(Map<String, String> operationToTool) {
        Map<String, String> reversed = new LinkedHashMap<>();
        operationToTool.forEach((operationId, tool) -> {
            String existing = reversed.putIfAbsent(tool, operationId);
            if (existing != null) {
                throw new IllegalStateException("duplicate MCP tool name: tool=" + tool
                        + ", operations=" + existing + "," + operationId);
            }
        });
        Map<String, String> result = new LinkedHashMap<>();
        operationToTool.forEach((operationId, tool) -> result.put(operationId, tool));
        return result;
    }
}
