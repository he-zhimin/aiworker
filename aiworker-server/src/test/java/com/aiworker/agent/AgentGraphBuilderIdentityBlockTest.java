package com.aiworker.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pin the static identity block appended to every agent's system prompt.
 * This is the cache-stable half of the self-introspection feature: the block
 * says "your identity comes from your own agent configuration" and names the
 * runtime platform, while the volatile model line lives in
 * RuntimeContextInjector.
 */
class AgentGraphBuilderIdentityBlockTest {

    @Test
    @DisplayName("identity block defers to agent config and names the platform")
    void identityBlockMentionsPlatformAndConfig() {
        String block = AgentGraphBuilder.ABOUT_YOU_BLOCK;

        assertTrue(block.contains("digital employee running on the aiworker platform"),
                "must name the platform: " + block);
        assertTrue(block.contains("defined by your own agent configuration"),
                "identity must defer to the agent config: " + block);
        assertTrue(block.contains("When asked who you are"),
                "must answer the self-introduction case: " + block);
    }
}
