package com.aiworker.security.credentials;

import com.aiworker.security.credentials.ProjectCredentialSource.ProjectCredential;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Resolves outbound git/PR credentials with a strict scope order so a tenant or
 * project can override the global default without the global token ever leaking
 * across scopes.
 *
 * <ul>
 *   <li>git: project DB credential → {@code AIWORKER_GIT_TOKEN_PROJECT_<id>}
 *       → {@code AIWORKER_GIT_TOKEN_WS_<id>} → {@code AIWORKER_GIT_TOKEN}</li>
 *   <li>PR: project DB credential → {@code AIWORKER_PR_TOKEN_PROJECT_<id>}
 *       → {@code AIWORKER_PR_TOKEN_WS_<id>} → {@code AIWORKER_PR_TOKEN}</li>
 * </ul>
 *
 * <p>Blank values count as missing. Returns {@code null} when nothing is set.
 * A failed DB lookup or decryption degrades to environment credentials rather
 * than interrupting a run.
 */
@Slf4j
@Component
public class CredentialResolver {

    private static final String GIT_TOKEN = "AIWORKER_GIT_TOKEN";
    private static final String GIT_TOKEN_WS = "AIWORKER_GIT_TOKEN_WS_";
    private static final String GIT_TOKEN_PROJECT = "AIWORKER_GIT_TOKEN_PROJECT_";
    private static final String PR_TOKEN = "AIWORKER_PR_TOKEN";
    private static final String PR_TOKEN_WS = "AIWORKER_PR_TOKEN_WS_";
    private static final String PR_TOKEN_PROJECT = "AIWORKER_PR_TOKEN_PROJECT_";

    private final Function<String, String> env;
    private final ProjectCredentialSource source;

    /** Environment-only construction kept for legacy wiring and tests. */
    public CredentialResolver() {
        this(System::getenv, null);
    }

    @Autowired
    public CredentialResolver(ProjectCredentialSource source) {
        this(System::getenv, source);
    }

    public CredentialResolver(Function<String, String> env) {
        this(env, null);
    }

    public CredentialResolver(Function<String, String> env, ProjectCredentialSource source) {
        this.env = env == null ? key -> null : env;
        this.source = source;
    }

    /** Environment-only lookup; never touches the database. */
    public String gitToken(long workspaceId) {
        return envGitToken(workspaceId, null);
    }

    /** Project-scoped git token for agent git operations and PR creation. */
    public String gitToken(long workspaceId, Long projectId) {
        if (projectId != null) {
            ProjectCredential stored = lookup(() -> source.byProjectId(workspaceId, projectId));
            if (stored != null && stored.token() != null && !stored.token().isBlank()) {
                return stored.token();
            }
        }
        return envGitToken(workspaceId, projectId);
    }

    /** Git token resolved by repository URL, used by multi-repository checkout. */
    public String gitToken(long workspaceId, String repoUrl) {
        if (repoUrl != null && !repoUrl.isBlank()) {
            ProjectCredential stored = lookup(() -> source.byRepoUrl(workspaceId, repoUrl));
            if (stored != null && stored.token() != null && !stored.token().isBlank()) {
                return stored.token();
            }
        }
        return envGitToken(workspaceId, null);
    }

    /** Token used for PR/MR HTTP calls. */
    public String prToken(long workspaceId, Long projectId) {
        if (projectId == null) {
            return firstNonBlank(PR_TOKEN_WS + workspaceId, PR_TOKEN);
        }
        ProjectCredential stored = lookup(() -> source.byProjectId(workspaceId, projectId));
        if (stored != null && stored.token() != null && !stored.token().isBlank()) {
            return stored.token();
        }
        return firstNonBlank(PR_TOKEN_PROJECT + projectId, PR_TOKEN_WS + workspaceId, PR_TOKEN);
    }

    private String envGitToken(long workspaceId, Long projectId) {
        return firstNonBlank(projectId == null ? null : GIT_TOKEN_PROJECT + projectId,
                GIT_TOKEN_WS + workspaceId, GIT_TOKEN);
    }

    private ProjectCredential lookup(Supplier<ProjectCredential> supplier) {
        if (source == null) return null;
        try {
            return supplier.get();
        } catch (RuntimeException e) {
            log.warn("project credential lookup failed; falling back to environment: {}",
                    e.getClass().getSimpleName());
            return null;
        }
    }

    private String firstNonBlank(String... keys) {
        for (String key : keys) {
            if (key == null) continue;
            String value = env.apply(key);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
