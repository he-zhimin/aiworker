package com.aiworker.llm.chatmodel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 共享 LLM HTTP 客户端：同一实例（连接池复用）、HTTP/1.1 钉死版本、10s 连接超时。
 */
class LlmHttpClientTest {

    @Test
    @DisplayName("both clients are process-wide singletons")
    void clientsAreSingletons() {
        assertSame(LlmHttpClient.shared(), LlmHttpClient.shared());
        assertSame(LlmHttpClient.sharedHttp1(), LlmHttpClient.sharedHttp1());
    }

    @Test
    @DisplayName("HTTP/1.1 client stays pinned to 1.1")
    void http1IsPinned() {
        assertEquals(HttpClient.Version.HTTP_1_1, LlmHttpClient.sharedHttp1().version());
    }

    @Test
    @DisplayName("connect timeout is the canonical 10s on both clients")
    void connectTimeoutConfigured() {
        assertTrue(LlmHttpClient.shared().connectTimeout().isPresent());
        assertEquals(HttpTimeouts.CONNECT_TIMEOUT, LlmHttpClient.shared().connectTimeout().orElseThrow());
        assertEquals(HttpTimeouts.CONNECT_TIMEOUT,
                LlmHttpClient.sharedHttp1().connectTimeout().orElseThrow());
    }
}