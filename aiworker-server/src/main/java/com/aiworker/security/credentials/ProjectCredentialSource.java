package com.aiworker.security.credentials;

/** Workspace-scoped lookup of a code project's stored git credential. */
public interface ProjectCredentialSource {

    record ProjectCredential(Long projectId, String username, String token) {
    }

    /** Cross-tenant, deleted and credential-less projects return null. */
    ProjectCredential byProjectId(long workspaceId, long projectId);

    /** Resolves by repository URL; cross-tenant and credential-less projects return null. */
    ProjectCredential byRepoUrl(long workspaceId, String repoUrl);
}
