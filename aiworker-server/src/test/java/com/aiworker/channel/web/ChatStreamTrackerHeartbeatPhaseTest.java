package com.aiworker.channel.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the heartbeat phase contract after a run ended. Heartbeats themselves
 * must keep flowing (proxy keep-alive + late async_task events); only the
 * advertised phase changes so a client that missed message_complete/done can
 * still converge to a terminal state.
 */
class ChatStreamTrackerHeartbeatPhaseTest {

    @Test
    @DisplayName("User-stopped runs advertise stopped")
    void stoppedRunAdvertisesStopped() {
        assertEquals("stopped", ChatStreamTracker.heartbeatPhase(true, true, "thinking"));
        assertEquals("stopped", ChatStreamTracker.heartbeatPhase(true, true, "executing_tool"));
    }

    @Test
    @DisplayName("Normally completed runs advertise completed, not thinking")
    void completedRunAdvertisesCompleted() {
        assertEquals("completed", ChatStreamTracker.heartbeatPhase(true, false, "thinking"));
        assertEquals("completed", ChatStreamTracker.heartbeatPhase(true, false, null));
    }

    @Test
    @DisplayName("Active runs still advertise their real phase")
    void activeRunKeepsPhase() {
        assertEquals("thinking", ChatStreamTracker.heartbeatPhase(false, false, "thinking"));
        assertEquals("executing_tool", ChatStreamTracker.heartbeatPhase(false, false, "executing_tool"));
        assertEquals("", ChatStreamTracker.heartbeatPhase(false, false, null));
    }
}
