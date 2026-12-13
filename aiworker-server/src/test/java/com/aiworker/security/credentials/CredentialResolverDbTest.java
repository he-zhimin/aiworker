package com.aiworker.security.credentials;

import com.aiworker.security.credentials.ProjectCredentialSource.ProjectCredential;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CredentialResolverDbTest {

    private final Map<String, String> env = new HashMap<>();

    private static class StubSource implements ProjectCredentialSource {
        ProjectCredential byId;
        ProjectCredential byUrl;
        RuntimeException failure;

        @Override
        public ProjectCredential byProjectId(long workspaceId, long projectId) {
            if (failure != null) throw failure;
            return byId;
        }

        @Override
        public ProjectCredential byRepoUrl(long workspaceId, String repoUrl) {
            if (failure != null) throw failure;
            return byUrl;
        }
    }

    @Test
    void dbTokenWinsOverEnv() {
        StubSource source = new StubSource();
        source.byId = new ProjectCredential(7L, "bot", "db-token");
        env.put("AIWORKER_GIT_TOKEN_PROJECT_7", "project-env");
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-env");

        assertEquals("db-token", new CredentialResolver(env::get, source).gitToken(9L, 7L));
        assertEquals("db-token", new CredentialResolver(env::get, source).prToken(9L, 7L));
    }

    @Test
    void projectEnvWinsOverWorkspaceEnv() {
        env.put("AIWORKER_GIT_TOKEN_PROJECT_7", "project-env");
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-env");
        env.put("AIWORKER_GIT_TOKEN", "global-env");

        assertEquals("project-env", new CredentialResolver(env::get, new StubSource()).gitToken(9L, 7L));
    }

    @Test
    void crossWorkspaceProjectIsIgnored() {
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-env");
        assertEquals("ws-env", new CredentialResolver(env::get, new StubSource()).gitToken(9L, 7L));
    }

    @Test
    void decryptFailureFallsBackToEnvAndDoesNotThrow() {
        StubSource source = new StubSource();
        source.failure = new IllegalStateException("cipher unavailable");
        env.put("AIWORKER_PR_TOKEN", "global-pr");

        assertEquals("global-pr", new CredentialResolver(env::get, source).prToken(9L, 7L));
    }

    @Test
    void repoUrlLookupUsedByCheckoutOverload() {
        StubSource source = new StubSource();
        source.byUrl = new ProjectCredential(7L, "bot", "repo-token");
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-env");

        assertEquals("repo-token",
                new CredentialResolver(env::get, source).gitToken(9L, "https://gitlab.example/g/repo.git"));
    }

    @Test
    void legacyGitTokenStillEnvironmentOnly() {
        StubSource source = new StubSource();
        source.byId = new ProjectCredential(7L, "bot", "db-token");
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-env");

        assertEquals("ws-env", new CredentialResolver(env::get, source).gitToken(9L));
    }
}
