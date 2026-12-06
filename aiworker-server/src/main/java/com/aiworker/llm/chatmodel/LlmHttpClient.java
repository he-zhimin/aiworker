package com.aiworker.llm.chatmodel;

import java.net.http.HttpClient;

/**
 * Process-wide HTTP clients for LLM traffic.
 *
 * <p>A JDK {@link HttpClient} owns its own connection pool and keep-alive
 * state, so creating one per chat-model build means every (agent, model)
 * pair re-dials its upstream and keeps an idle pool nobody else can use.
 * Sharing two instances — a default one and an HTTP/1.1-pinned one for the
 * self-hosted OpenAI-compatible servers that choke on the H2C upgrade probe
 * — lets all agents/models of a provider reuse the same sockets.
 *
 * <p>Read timeouts are applied per request by the request factory /
 * connector, not here, so sharing does not leak one model's timeout into
 * another's requests. Connect timeout is the canonical 10s.
 */
public final class LlmHttpClient {

    private static final HttpClient SHARED = HttpClient.newBuilder()
            .connectTimeout(HttpTimeouts.CONNECT_TIMEOUT)
            .build();

    private static final HttpClient SHARED_HTTP1 = HttpClient.newBuilder()
            .connectTimeout(HttpTimeouts.CONNECT_TIMEOUT)
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private LlmHttpClient() {}

    /** Default-version shared client (HTTP/2 when the endpoint negotiates it). */
    public static HttpClient shared() {
        return SHARED;
    }

    /** HTTP/1.1-pinned shared client for self-hosted OpenAI-compatible servers. */
    public static HttpClient sharedHttp1() {
        return SHARED_HTTP1;
    }
}