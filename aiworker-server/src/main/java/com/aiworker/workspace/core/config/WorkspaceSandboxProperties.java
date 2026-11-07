package com.aiworker.workspace.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Workspace filesystem sandbox configuration.
 * <p>
 * Backs the global fallback boundary enforced by
 * {@link com.aiworker.tool.guard.WorkspacePathGuard}. When a conversation has no
 * per-workspace base path configured, file and shell tools are confined to
 * {@link #root} instead of running unconstrained against the whole filesystem.
 * This is the fail-closed default for the common out-of-the-box state where a
 * workspace's {@code base_path} column is unset.
 *
 * @author aiworker Team
 */
@Data
@ConfigurationProperties(prefix = "aiworker.workspace.sandbox")
public class WorkspaceSandboxProperties {

    /**
     * Whether the global fallback sandbox root is enforced. When {@code false},
     * conversations without a configured workspace base path run unconstrained
     * (the legacy behaviour) — an escape hatch for operators who deliberately
     * want agents to reach outside any single directory.
     */
    private boolean enabled = true;

    /**
     * Opt-in strict per-member storage isolation. When {@code true}, file and shell
     * tools are confined to a private directory scoped to {@code (workspace, user)}
     * instead of the whole workspace base path, and all member file IO goes through
     * the symlink-safe {@code MemberFileAccess} path. Existing deployments keep the
     * legacy workspace-wide behaviour until an operator explicitly turns this on.
     */
    private boolean memberIsolationEnabled = false;

    /**
     * Global fallback sandbox root, used when no per-workspace base path is set.
     * Defaults to {@code <working dir>/data/workspace}, alongside the H2 data
     * directory. The directory is created at startup if missing.
     */
    private String root = System.getProperty("user.dir") + "/data/workspace";
}
