package com.aiworker.operations.mcp;

import com.aiworker.workspace.core.config.WorkspaceDefaults;

final class OperationCallerResolverSupport {

    private OperationCallerResolverSupport() {
    }

    static long parseWorkspace(String header) {
        if (header == null || header.isBlank()) {
            return WorkspaceDefaults.id();
        }
        try {
            return WorkspaceDefaults.orDefault(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return WorkspaceDefaults.id();
        }
    }
}
