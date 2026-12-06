package com.aiworker.workflow.runtime;

import java.util.Map;

public record TeamNodeResult(String content, Map<String, Object> metadata) {
    public TeamNodeResult {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
