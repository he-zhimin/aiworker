package com.aiworker.common.security;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SecretEnvFilterTest {

    @Test
    void sensitiveKeysAreDetectedCaseInsensitively() {
        assertTrue(SecretEnvFilter.isSensitiveKey("AIWORKER_GIT_TOKEN"));
        assertTrue(SecretEnvFilter.isSensitiveKey("AWS_SECRET_ACCESS_KEY"));
        assertTrue(SecretEnvFilter.isSensitiveKey("DB_PASSWORD"));
        assertTrue(SecretEnvFilter.isSensitiveKey("GITHUB_CREDENTIALS"));
        assertTrue(SecretEnvFilter.isSensitiveKey("openai_api_key"));

        assertFalse(SecretEnvFilter.isSensitiveKey("PATH"));
        assertFalse(SecretEnvFilter.isSensitiveKey("HOME"));
        assertFalse(SecretEnvFilter.isSensitiveKey(null));
    }

    @Test
    void stripSensitiveRemovesSecretsButKeepsRuntimePaths() {
        Map<String, String> env = new HashMap<>();
        env.put("AIWORKER_GIT_TOKEN", "t");
        env.put("AWS_SECRET_ACCESS_KEY", "s");
        env.put("DB_PASSWORD", "p");
        env.put("GITHUB_CREDENTIALS", "c");
        env.put("PATH", "/usr/bin");
        env.put("HOME", "/home/u");

        Map<String, String> stripped = SecretEnvFilter.stripSensitive(env);

        assertSame(env, stripped);
        assertFalse(env.containsKey("AIWORKER_GIT_TOKEN"));
        assertFalse(env.containsKey("AWS_SECRET_ACCESS_KEY"));
        assertFalse(env.containsKey("DB_PASSWORD"));
        assertFalse(env.containsKey("GITHUB_CREDENTIALS"));
        assertEquals("/usr/bin", env.get("PATH"));
        assertEquals("/home/u", env.get("HOME"));
    }
}
