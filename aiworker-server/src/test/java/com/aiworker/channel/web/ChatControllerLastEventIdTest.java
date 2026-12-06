package com.aiworker.channel.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChatControllerLastEventIdTest {

    @Test
    @DisplayName("body lastEventId wins over the SSE header")
    void bodyWins() {
        assertThat(ChatController.resolveLastEventId(12L, "99")).isEqualTo(12L);
    }

    @Test
    @DisplayName("standard Last-Event-ID header is used when the body omits it")
    void headerFallback() {
        assertThat(ChatController.resolveLastEventId(null, "42")).isEqualTo(42L);
        assertThat(ChatController.resolveLastEventId(null, " 42 ")).isEqualTo(42L);
    }

    @Test
    @DisplayName("malformed or negative values collapse to zero")
    void invalidCollapsesToZero() {
        assertThat(ChatController.resolveLastEventId(null, null)).isZero();
        assertThat(ChatController.resolveLastEventId(null, "abc")).isZero();
        assertThat(ChatController.resolveLastEventId(null, "-5")).isZero();
        assertThat(ChatController.resolveLastEventId(-1L, null)).isZero();
    }
}