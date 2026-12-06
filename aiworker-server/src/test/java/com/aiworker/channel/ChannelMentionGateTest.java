package com.aiworker.channel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 群聊 @ 提及闸门的真值表：私聊永不拦截；平台无法判断时放行。
 */
class ChannelMentionGateTest {

    @Test
    void directMessageAlwaysPasses() {
        assertFalse(AbstractChannelAdapter.shouldDropForMissingMention(true, true, false));
        assertFalse(AbstractChannelAdapter.shouldDropForMissingMention(true, true, null));
    }

    @Test
    void groupWithoutMentionDropsWhenRequireMentionOn() {
        assertTrue(AbstractChannelAdapter.shouldDropForMissingMention(false, true, false));
    }

    @Test
    void groupWithMentionPasses() {
        assertFalse(AbstractChannelAdapter.shouldDropForMissingMention(false, true, true));
    }

    @Test
    void unknownMentionSignalFailsOpen() {
        assertFalse(AbstractChannelAdapter.shouldDropForMissingMention(false, true, null));
    }

    @Test
    void requireMentionOffPassesEveryGroupMessage() {
        assertFalse(AbstractChannelAdapter.shouldDropForMissingMention(false, false, false));
    }
}