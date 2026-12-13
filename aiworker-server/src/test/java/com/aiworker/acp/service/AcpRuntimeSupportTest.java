package com.aiworker.acp.service;

import com.aiworker.acp.model.AcpEndpointEntity;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class AcpRuntimeSupportTest {

    private final AcpRuntimeSupport support = new AcpRuntimeSupport(null);

    @Test
    void explicitExecutableIsNeverOverwritten() {
        AcpEndpointEntity endpoint = claudeEndpoint();
        Map<String, String> env = Map.of(
                AcpRuntimeSupport.CLAUDE_EXECUTABLE_ENV, "D:\\custom\\claude.exe");

        Map<String, String> result = support.withClaudeExecutableHint(endpoint, env);

        assertEquals("D:\\custom\\claude.exe", result.get(AcpRuntimeSupport.CLAUDE_EXECUTABLE_ENV));
    }

    @Test
    void blankOverrideDoesNotHideInheritedExecutable() {
        AcpEndpointEntity endpoint = claudeEndpoint();
        Map<String, String> env = Map.of(AcpRuntimeSupport.CLAUDE_EXECUTABLE_ENV, "  ");

        Map<String, String> result = support.withClaudeExecutableHint(endpoint, env);

        assertFalse(result.containsKey(AcpRuntimeSupport.CLAUDE_EXECUTABLE_ENV)
                        && result.get(AcpRuntimeSupport.CLAUDE_EXECUTABLE_ENV).isBlank(),
                "a blank override must be removed so the inherited env can win");
    }

    @Test
    void nonClaudeEndpointIsNotTouched() {
        AcpEndpointEntity endpoint = new AcpEndpointEntity();
        endpoint.setName("codex");
        endpoint.setCommand("npx");
        endpoint.setArgsJson("[\"-y\",\"@zed-industries/codex-acp\"]");

        Map<String, String> result = support.withClaudeExecutableHint(endpoint, Map.of("KEEP", "1"));

        assertEquals(Map.of("KEEP", "1"), result);
    }

    private static AcpEndpointEntity claudeEndpoint() {
        AcpEndpointEntity endpoint = new AcpEndpointEntity();
        endpoint.setName("claude-code");
        endpoint.setCommand("npx");
        endpoint.setArgsJson("[\"-y\",\"@agentclientprotocol/claude-agent-acp@0.106.0\"]");
        return endpoint;
    }
}
