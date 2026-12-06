package com.aiworker.operations;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class OperationSchemas {

    private OperationSchemas() {
    }

    public static Map<String, Object> object(Map<String, Map<String, Object>> properties,
                                             List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties == null ? Map.of() : properties);
        schema.put("required", required == null ? List.of() : required);
        schema.put("additionalProperties", false);
        return schema;
    }

    public static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    public static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }
}
