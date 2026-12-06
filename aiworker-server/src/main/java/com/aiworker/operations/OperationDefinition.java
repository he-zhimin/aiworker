package com.aiworker.operations;

import java.util.Map;

public record OperationDefinition(String id, String title, String description,
                                  String minRole, boolean mutating, Map<String, Object> inputSchema) {

    public OperationDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("operation id is required");
        }
        if (title == null || title.isBlank()) {
            title = id;
        }
        if (description == null) {
            description = "";
        }
        if (minRole == null || minRole.isBlank()) {
            minRole = "viewer";
        }
        minRole = minRole.trim().toLowerCase();
        if (inputSchema == null) {
            inputSchema = Map.of("type", "object", "properties", Map.of());
        }
    }
}
