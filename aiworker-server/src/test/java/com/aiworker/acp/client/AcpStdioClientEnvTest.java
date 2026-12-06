package com.aiworker.acp.client;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AcpStdioClientEnvTest {

    @Test
    void inheritedSecretsAreStrippedButPathsSurvive() {
        Map<String, String> inherited = new HashMap<>();
        inherited.put("AIWORKER_GIT_TOKEN", "inherit-git");
        inherited.put("AIWORKER_PR_TOKEN", "inherit-pr");
        inherited.put("PATH", "/usr/bin");

        Map<String, String> env = AcpStdioClient.prepareEnvironment(inherited, null);

        assertFalse(env.containsKey("AIWORKER_GIT_TOKEN"));
        assertFalse(env.containsKey("AIWORKER_PR_TOKEN"));
        assertEquals("/usr/bin", env.get("PATH"));
    }

    @Test
    void explicitOverridesAreKeptEvenWhenSensitive() {
        Map<String, String> inherited = new HashMap<>();
        inherited.put("AIWORKER_GIT_TOKEN", "inherit-git");

        Map<String, String> env = AcpStdioClient.prepareEnvironment(inherited,
                Map.of("AIWORKER_GIT_TOKEN", "explicit-git"));

        assertEquals("explicit-git", env.get("AIWORKER_GIT_TOKEN"));
    }

    @Test
    void nodeOptionsIsAlwaysRemoved() {
        Map<String, String> inherited = new HashMap<>();
        inherited.put("NODE_OPTIONS", "--require=shim");

        Map<String, String> env = AcpStdioClient.prepareEnvironment(inherited,
                Map.of("NODE_OPTIONS", "--require=override"));

        assertFalse(env.containsKey("NODE_OPTIONS"));
    }
}
