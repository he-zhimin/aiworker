package com.aiworker.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import com.aiworker.aiworkerApplication;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP smoke test for the primary user journey:
 * login → register a custom provider pointing at a local OpenAI-compatible
 * stub → create an agent → stream a chat turn and receive {@code done/completed}.
 *
 * <p>Unlike the unit and slice tests, this boots the real servlet container,
 * Flyway schema, seed data and the production agent pipeline. The only
 * substituted piece is the outbound LLM endpoint, which is a JDK
 * {@link HttpServer} speaking the OpenAI chat-completions wire format.
 */
@SpringBootTest(
        classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:e2e_smoke_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=e2e-smoke-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999"
})
class E2ESmokeTest {

    private static final String PROVIDER_ID = "e2e-stub";
    private static final String MODEL_ID = "stub-model";
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(90);

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    private HttpServer stub;
    private final AtomicInteger completionCalls = new AtomicInteger();
    private HttpClient http;

    @BeforeEach
    void startStub() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", this::handleStubRequest);
        stub.start();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterEach
    void stopStub() {
        if (stub != null) {
            stub.stop(0);
        }
    }

    @Test
    @DisplayName("login → create agent → mock model chat completes")
    void loginCreateAgentAndReceiveCompletedReply() throws Exception {
        String token = login();

        createProvider(token);
        setActiveModel(token);
        long agentId = createAgent(token);

        String conversationId = "e2e-smoke-" + UUID.randomUUID();
        String donePayload = streamChat(token, agentId, conversationId);

        assertTrue(donePayload.contains("\"status\":\"completed\""),
                "expected a completed done event, got: " + donePayload);
        assertTrue(completionCalls.get() > 0,
                "the agent runtime never called the model provider");
    }

    // ==================== steps ====================

    private String login() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/auth/login"))
                .timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/json;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin123"))))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode root = objectMapper.readTree(response.body());
        assertEquals(200, root.path("code").asInt(), "login failed: " + response.body());
        String token = root.path("data").path("token").asText(null);
        assertNotNull(token, "login returned no token: " + response.body());
        return token;
    }

    private void createProvider(String token) throws Exception {
        Map<String, Object> body = Map.of(
                "id", PROVIDER_ID,
                "name", "E2E Stub",
                "defaultBaseUrl", "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1",
                "protocol", "openai-compatible",
                "chatModel", MODEL_ID,
                "requireApiKey", false,
                "models", List.of(Map.of("id", MODEL_ID, "name", "Stub Model")));
        JsonNode root = postJson("/api/v1/models/custom-providers", token, body);
        assertEquals(200, root.path("code").asInt(), "provider creation failed: " + root);
    }

    private void setActiveModel(String token) throws Exception {
        JsonNode root = putJson("/api/v1/models/active", token,
                Map.of("providerId", PROVIDER_ID, "model", MODEL_ID));
        assertEquals(200, root.path("code").asInt(), "activating model failed: " + root);
        assertEquals(PROVIDER_ID, root.path("data").path("activeLlm").path("providerId").asText(),
                "active model not applied: " + root);
    }

    private long createAgent(String token) throws Exception {
        Map<String, Object> body = Map.of(
                "name", "E2E Smoke Agent",
                "agentType", "react",
                "systemPrompt", "你是冒烟测试员工，只回复 ok。",
                "maxIterations", 2,
                "enabled", true);
        JsonNode root = postJson("/api/v1/agents", token, body);
        assertEquals(200, root.path("code").asInt(), "agent creation failed: " + root);
        long id = root.path("data").path("id").asLong(0);
        assertTrue(id > 0, "agent id missing: " + root);
        return id;
    }

    /** Consume the SSE stream until the {@code done} event and return its data line. */
    private String streamChat(String token, long agentId, String conversationId) throws Exception {
        Map<String, Object> body = Map.of(
                "agentId", agentId,
                "conversationId", conversationId,
                "message", "hi");
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/chat/stream"))
                .timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Authorization", "Bearer " + token)
                .header("X-Workspace-Id", "1")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<Stream<String>> response = http.send(request, HttpResponse.BodyHandlers.ofLines());
        assertEquals(200, response.statusCode(), "chat stream rejected: HTTP " + response.statusCode());

        List<String> events = new ArrayList<>();
        String currentEvent = "";
        String doneData = null;
        try (Stream<String> lines = response.body()) {
            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                String line = it.next();
                if (line.startsWith("event:")) {
                    currentEvent = line.substring("event:".length()).trim();
                    events.add(currentEvent);
                } else if (line.startsWith("data:") && "done".equals(currentEvent)) {
                    doneData = line.substring("data:".length()).trim();
                    break;
                }
            }
        }
        assertNotNull(doneData, "stream ended without a done event; saw: " + events);
        assertFalse(events.contains("error") && doneData.contains("stream_not_local"),
                "unexpected stream state: " + doneData);
        return doneData;
    }

    // ==================== stub ====================

    private void handleStubRequest(HttpExchange exchange) throws IOException {
        try (exchange) {
            if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                respond(exchange, 200, "application/json",
                        "{\"object\":\"list\",\"data\":[{\"id\":\"" + MODEL_ID + "\",\"object\":\"model\"}]}");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            completionCalls.incrementAndGet();
            if (body.contains("\"stream\":true")) {
                String sse = ""
                        + "data: {\"id\":\"chatcmpl-e2e\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                        + "\"model\":\"" + MODEL_ID + "\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"role\":\"assistant\",\"content\":\"ok\"},\"finish_reason\":null}]}\n\n"
                        + "data: {\"id\":\"chatcmpl-e2e\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                        + "\"model\":\"" + MODEL_ID + "\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                        + "data: [DONE]\n\n";
                respond(exchange, 200, "text/event-stream; charset=utf-8", sse);
            } else {
                respond(exchange, 200, "application/json",
                        "{\"id\":\"chatcmpl-e2e\",\"object\":\"chat.completion\",\"created\":1,"
                                + "\"model\":\"" + MODEL_ID + "\",\"choices\":[{\"index\":0,"
                                + "\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
                                + "\"finish_reason\":\"stop\"}],"
                                + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}");
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    // ==================== http helpers ====================

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode postJson(String path, String token, Object body) throws Exception {
        return sendJson("POST", path, token, body);
    }

    private JsonNode putJson(String path, String token, Object body) throws Exception {
        return sendJson("PUT", path, token, body);
    }

    private JsonNode sendJson(String method, String path, String token, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Authorization", "Bearer " + token)
                .header("X-Workspace-Id", "1")
                .method(method, HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), method + " " + path + " failed: " + response.body());
        return objectMapper.readTree(response.body());
    }
}