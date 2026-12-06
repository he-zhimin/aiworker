package com.aiworker.security.credentials;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CredentialResolverTest {

    private final Map<String, String> env = new HashMap<>();

    private CredentialResolver resolver() {
        return new CredentialResolver(env::get);
    }

    @Test
    void gitTokenPrefersWorkspaceScope() {
        env.put("AIWORKER_GIT_TOKEN_WS_9", "ws-token");
        env.put("AIWORKER_GIT_TOKEN", "global-token");

        assertEquals("ws-token", resolver().gitToken(9L));
    }

    @Test
    void gitTokenFallsBackToGlobalThenNull() {
        env.put("AIWORKER_GIT_TOKEN", "global-token");
        assertEquals("global-token", resolver().gitToken(9L));

        env.clear();
        assertNull(resolver().gitToken(9L));
    }

    @Test
    void prTokenPrefersProjectThenWorkspaceThenGlobal() {
        env.put("AIWORKER_PR_TOKEN_PROJECT_7", "project-token");
        env.put("AIWORKER_PR_TOKEN_WS_9", "ws-token");
        env.put("AIWORKER_PR_TOKEN", "global-token");
        assertEquals("project-token", resolver().prToken(9L, 7L));

        env.remove("AIWORKER_PR_TOKEN_PROJECT_7");
        assertEquals("ws-token", resolver().prToken(9L, 7L));

        env.remove("AIWORKER_PR_TOKEN_WS_9");
        assertEquals("global-token", resolver().prToken(9L, 7L));

        env.clear();
        assertNull(resolver().prToken(9L, 7L));
    }

    @Test
    void blankValuesCountAsMissing() {
        env.put("AIWORKER_PR_TOKEN_PROJECT_7", "   ");
        env.put("AIWORKER_PR_TOKEN_WS_9", "");
        env.put("AIWORKER_PR_TOKEN", "global-token");

        assertEquals("global-token", resolver().prToken(9L, 7L));
    }
}
