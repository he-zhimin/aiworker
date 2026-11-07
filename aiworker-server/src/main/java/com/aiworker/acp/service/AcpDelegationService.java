package com.aiworker.acp.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import com.aiworker.acp.client.AcpSessionRegistry;
import com.aiworker.acp.client.AcpStdioClient;
import com.aiworker.acp.model.AcpEndpointEntity;
import com.aiworker.config.AicodingProperties;
import com.aiworker.exception.aiworkerException;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * RFC-090 Phase 7b — delegation to an external ACP agent with session reuse.
 *
 * <p>Key improvements over v1:
 * <ul>
 *   <li><b>Session reuse</b> — caches {@link AcpStdioClient} + sessionId per
 *       (endpoint, cwd) via {@link AcpSessionRegistry}. Avoids 15s cold-start
 *       on every call.</li>
 *   <li><b>Configurable timeouts</b> — handshake (initialize+session/new) and
 *       per-prompt timeouts from {@code ai-coding.acp-delegation}.</li>
 *   <li><b>Cancellation</b> — in-flight prompt can be cancelled via
 *       {@link AcpSessionRegistry#cancel(String)}.</li>
 *   <li><b>Streaming hook</b> — optional {@code chunkSink} receives each
 *       {@code agent_message_chunk} as it arrives, enabling SSE relay.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AcpDelegationService {

    private final ObjectMapper objectMapper;
    private final AcpEndpointService endpointService;
    private final AcpRuntimeSupport runtimeSupport;
    private final AcpSessionRegistry sessionRegistry;
    private final AicodingProperties props;

    /**
     * Run an ACP prompt against {@code endpointName} with optional streaming.
     *
     * @param endpointName  ACP endpoint slug (e.g. "claude-code")
     * @param userPrompt    the prompt text
     * @param cwdHint       optional working directory override
     * @param chunkSink     optional consumer for streaming {@code agent_message_chunk}s
     * @return accumulated response text
     */
    public String prompt(String endpointName, String userPrompt, String cwdHint, Consumer<String> chunkSink) {
        if (endpointName == null || endpointName.isBlank()) {
            throw new aiworkerException("err.acp.endpoint_required", "ACP endpoint name is required");
        }
        if (userPrompt == null || userPrompt.isBlank()) {
            throw new aiworkerException("err.acp.prompt_required", "ACP prompt is required");
        }

        AcpEndpointEntity endpoint = endpointService.findByName(endpointName);
        if (endpoint == null) {
            throw new aiworkerException("err.acp.endpoint_not_found", "ACP endpoint not found: " + endpointName);
        }
        if (!Boolean.TRUE.equals(endpoint.getEnabled())) {
            throw new aiworkerException("err.acp.endpoint_disabled",
                    "ACP endpoint '" + endpointName + "' is disabled — enable it in Settings ▸ ACP Endpoints");
        }

        boolean trusted = !Boolean.FALSE.equals(endpoint.getTrusted());
        String resolvedCwd = runtimeSupport.resolveCwd(endpoint, cwdHint);

        // Get or create reusable session
        AcpSessionRegistry.SessionHandle handle;
        try {
            handle = sessionRegistry.getOrCreate(endpointName, cwdHint, AcpSessionRegistry::defaultKey);
        } catch (Exception e) {
            throw new aiworkerException("err.acp.session_create_failed",
                    "Failed to create ACP session for '" + endpointName + "': " + e.getMessage());
        }

        // Wire streaming notification handler if sink provided
        StringBuilder accumulator = new StringBuilder();
        Consumer<String> originalSink = chunkSink;
        Consumer<String> teeSink = text -> {
            if (!text.isEmpty()) accumulator.append(text);
            if (originalSink != null) originalSink.accept(text);
        };

        // Temporarily swap notification handler for streaming
        Consumer<JsonNode> originalNotificationHandler = null;
        try {
            originalNotificationHandler = handle.client.getNotificationHandler();
            handle.client.setNotificationHandler(msg -> {
                String method = msg.path("method").asText("");
                if (!"session/update".equals(method)) return;
                JsonNode update = msg.path("params").path("update");
                if (update.isMissingNode() || update.isNull()) return;
                String type = update.path("sessionUpdate").asText(update.path("type").asText(""));
                if ("agent_message_chunk".equals(type) || "agent-message-chunk".equals(type)) {
                    String text = extractText(update.path("content"));
                    if (!text.isEmpty() && teeSink != null) teeSink.accept(text);
                }
            });

            // Ensure session is not busy
            if (handle.inFlight.get()) {
                throw new aiworkerException("err.acp.session_busy",
                        "ACP session already has an in-flight prompt: " + handle.key);
            }
            handle.inFlight.set(true);
            sessionRegistry.markBusy(handle.key);

            long promptTimeoutMs = props.getAcpDelegation().getSessionTimeoutSecs() * 1000L;
            ObjectNode promptParams = objectMapper.createObjectNode();
            promptParams.put("sessionId", handle.sessionId);
            promptParams.set("prompt", buildPromptArray(userPrompt));

            JsonNode resp = handle.client.sendRequest("session/prompt", promptParams, promptTimeoutMs);
            // Success — response already accumulated via notification handler
            return accumulator.toString().trim();

        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            log.warn("ACP delegation failed for endpoint '{}': {}", handle.key, e.getMessage());
            String authHint = runtimeSupport.translateAuthError(endpoint, e.getMessage());
            if (authHint != null) {
                throw new aiworkerException("err.acp.auth_failed", authHint);
            }
            throw new aiworkerException("err.acp.delegation_failed",
                    "ACP delegation to '" + endpointName + "' failed: " + e.getMessage());
        } finally {
            // Restore original notification handler
            if (originalNotificationHandler != null) {
                handle.client.setNotificationHandler(originalNotificationHandler);
            }
            handle.inFlight.set(false);
            sessionRegistry.markIdle(handle.key);
        }
    }

    /**
     * Convenience overload without streaming sink.
     */
    public String prompt(String endpointName, String userPrompt, String cwdHint) {
        return prompt(endpointName, userPrompt, cwdHint, null);
    }

    /**
     * Cancel an in-flight prompt on the given endpoint/cwd.
     */
    public void cancel(String endpointName, String cwdHint) {
        String key = AcpSessionRegistry.defaultKey(endpointName,
                runtimeSupport.resolveCwd(endpointService.findByName(endpointName), cwdHint));
        sessionRegistry.cancel(key);
    }

    /**
     * Terminate and evict a cached session.
     */
    public void terminateSession(String endpointName, String cwdHint) {
        String key = AcpSessionRegistry.defaultKey(endpointName,
                runtimeSupport.resolveCwd(endpointService.findByName(endpointName), cwdHint));
        sessionRegistry.terminate(key);
    }

    private ArrayNode buildPromptArray(String text) {
        var arr = objectMapper.createArrayNode();
        ObjectNode block = objectMapper.createObjectNode();
        block.put("type", "text");
        block.put("text", text);
        arr.add(block);
        return arr;
    }

    private String extractText(JsonNode content) {
        if (content == null || content.isNull()) return "";
        if (content.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : content) sb.append(extractText(item));
            return sb.toString();
        }
        JsonNode text = content.get("text");
        if (text != null && text.isTextual()) return text.asText("");
        JsonNode resource = content.get("resource");
        if (resource != null) {
            JsonNode rt = resource.get("text");
            if (rt != null && rt.isTextual()) return rt.asText("");
        }
        return "";
    }
}