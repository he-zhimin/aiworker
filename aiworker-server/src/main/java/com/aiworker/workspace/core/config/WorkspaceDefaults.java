package com.aiworker.workspace.core.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Single source of truth for the fallback workspace used when a request or a
 * background job carries no workspace context.
 *
 * <p>Configured via {@code aiworker.workspace.default-id} (env
 * {@code AIWORKER_WORKSPACE_DEFAULT_ID}) and must match the bootstrap row
 * created by {@link WorkspaceSchemaMigration}. Statically accessible so the
 * existing static normalisation helpers do not need to thread a bean through
 * every call site.
 */
@Component
public class WorkspaceDefaults {

    private static volatile long defaultId = 1L;

    public WorkspaceDefaults(@Value("${aiworker.workspace.default-id:1}") long defaultId) {
        WorkspaceDefaults.defaultId = defaultId;
    }

    /** Configured fallback workspace id. */
    public static long id() {
        return defaultId;
    }

    /** Returns {@code workspaceId} when positive, otherwise the configured fallback. */
    public static long orDefault(Long workspaceId) {
        return workspaceId != null && workspaceId > 0 ? workspaceId : defaultId;
    }

    /** Returns {@code workspaceId} when positive, otherwise the configured fallback. */
    public static long orDefault(long workspaceId) {
        return workspaceId > 0 ? workspaceId : defaultId;
    }
}