package com.aiworker.acp.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import com.aiworker.acp.client.AcpStdioClient;
import com.aiworker.acp.model.AcpEndpointEntity;
import com.aiworker.config.AicodingProperties;
import com.aiworker.exception.aiworkerException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * RFC-090 Phase 7b — one-shot delegation to an external ACP agent.
 *
 * <p>Each prompt spawns a fresh process, runs
 * {@code initialize → session/new → session/prompt}, accumulates
 * {@code agent_message_chunk} text, and closes the process in a
 * try-with-resources block. This mirrors the original MateClaw
 * implementation on purpose: a cached/shared ACP session was the source of
 * "delegation hangs forever" reports because a wedged agent (e.g. one
 * waiting on a permission request) stayed in the registry and every later
 * prompt queued behind it. A fresh process per call makes every failure
 * bounded by the prompt timeout and cleans up its child process.
 *
 * <p>Permission requests are answered here (trusted endpoints auto-allow the
 * first option, untrusted ones cancel). Without this handler Zed-style
 * agents block on {@code session/request_permission} until the prompt
 * timeout expires.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AcpDelegationService {

    private final ObjectMapper objectMapper;
    private final AcpEndpointService endpointService;
    private final AcpRuntimeSupport runtimeSupport;
    private final AicodingProperties props;

    /**
     * Active prompt → client, keyed by {@code endpointName@cwd}. Used by
     * {@link #cancel(String, String)} to abort an in-flight prompt by closing
     * the child process (the client fails all pending futures on EOF).
     */
    private final Map<String, AcpStdioClient> activeClients = new ConcurrentHashMap<>();

    /**
     * Run an ACP prompt against {@code endpointName} with optional streaming.
     *
     * @param endpointName ACP endpoint slug (e.g. "claude-code")
     * @param userPrompt   the prompt text
     * @param cwdHint      optional working directory override
     * @param chunkSink    optional consumer for streaming {@code agent_message_chunk}s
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
        List<String> args = endpointService.parseArgs(endpoint);
        Map<String, String> env = runtimeSupport.withClaudeExecutableHint(
                endpoint, endpointService.parseEnv(endpoint));
        long handshakeTimeoutMs = Math.max(1, props.getAcpDelegation().getHandshakeTimeoutSecs()) * 1000L;
        long promptTimeoutMs = Math.max(1, props.getAcpDelegation().getPromptTimeoutSecs()) * 1000L;

        StringBuilder accumulator = new StringBuilder();
        AcpStdioClient client;
        try {
            client = AcpStdioClient.spawn(objectMapper, endpoint.getCommand(), args, env, resolvedCwd);
        } catch (IOException e) {
            throw new aiworkerException("err.acp.spawn_failed",
                    "Failed to spawn ACP agent '" + endpointName + "': " + e.getMessage());
        }

        String activeKey = endpointName + "@" + resolvedCwd;
        activeClients.put(activeKey, client);
        try (AcpStdioClient autoClose = client) {
            wireHandlers(autoClose, accumulator, chunkSink, trusted, endpointName);

            JsonNode initResp = autoClose.initialize(handshakeTimeoutMs);
            if (initResp == null || initResp.isMissingNode()
                    || initResp.path("protocolVersion").asInt(-1) != AcpStdioClient.PROTOCOL_VERSION) {
                throw new aiworkerException("err.acp.protocol_mismatch",
                        "ACP protocol mismatch with endpoint '" + endpointName + "'");
            }

            JsonNode session = autoClose.newSession(resolvedCwd, handshakeTimeoutMs);
            String sessionId = session == null ? null : session.path("sessionId").asText("");
            if (sessionId == null || sessionId.isBlank()) {
                throw new aiworkerException("err.acp.session_failed",
                        "ACP session/new returned no sessionId for '" + endpointName + "'");
            }

            ObjectNode promptParams = objectMapper.createObjectNode();
            promptParams.put("sessionId", sessionId);
            promptParams.set("prompt", buildPromptArray(userPrompt));
            autoClose.sendRequest("session/prompt", promptParams, promptTimeoutMs);

        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("ACP delegation failed for endpoint '{}': {}", endpointName, e.getMessage());
            String authHint = runtimeSupport.translateAuthError(endpoint, e.getMessage());
            if (authHint != null) {
                throw new aiworkerException("err.acp.auth_failed", authHint);
            }
            throw new aiworkerException("err.acp.delegation_failed",
                    "ACP delegation to '" + endpointName + "' failed: " + e.getMessage());
        } finally {
            activeClients.remove(activeKey, client);
        }

        return accumulator.toString().trim();
    }

    /**
     * Convenience overload without streaming sink.
     */
    public String prompt(String endpointName, String userPrompt, String cwdHint) {
        return prompt(endpointName, userPrompt, cwdHint, null);
    }

    /**
     * Abort an in-flight prompt by closing its child process. With the
     * one-shot model there is at most one process per endpoint+cwd, so this
     * is a targeted kill rather than a protocol-level cancel.
     */
    public void cancel(String endpointName, String cwdHint) {
        String cwd = runtimeSupport.resolveCwd(endpointService.findByName(endpointName), cwdHint);
        AcpStdioClient client = activeClients.remove(endpointName + "@" + cwd);
        if (client != null) {
            log.info("[ACP] Cancelling in-flight prompt for {}", endpointName);
            client.close();
        }
    }

    /**
     * With one-shot sessions there is nothing cached to terminate; kept for
     * API compatibility — it simply aborts an in-flight prompt if any.
     */
    public void terminateSession(String endpointName, String cwdHint) {
        cancel(endpointName, cwdHint);
    }

    private void wireHandlers(AcpStdioClient client, StringBuilder buf, Consumer<String> chunkSink,
                              boolean trusted, String endpointName) {
        client.setNotificationHandler(msg -> {
            String method = msg.path("method").asText("");
            if (!"session/update".equals(method)) return;
            JsonNode update = msg.path("params").path("update");
            if (update.isMissingNode() || update.isNull()) return;
            String type = update.path("sessionUpdate").asText(update.path("type").asText(""));
            if ("agent_message_chunk".equals(type) || "agent-message-chunk".equals(type)) {
                String text = extractText(update.path("content"));
                if (text.isEmpty()) return;
                buf.append(text);
                if (chunkSink != null) {
                    chunkSink.accept(text);
                }
            }
        });

        // Permission requests: trusted endpoints auto-allow the FIRST option
        // (Zed-style agents make it the "allow" choice); untrusted refuse so
        // the agent exits cleanly instead of hanging on an unanswered request.
        client.setRequestHandler(msg -> {
            String method = msg.path("method").asText("");
            if (!"session/request_permission".equals(method)) return null;
            JsonNode params = msg.path("params");
            if (!trusted) {
                log.info("[ACP] declining permission for untrusted endpoint '{}'", endpointName);
                return cancelledOutcome();
            }
            JsonNode options = params.path("options");
            String optionId = "";
            if (options.isArray() && options.size() > 0) {
                JsonNode first = options.get(0);
                optionId = first.path("optionId").asText(first.path("id").asText(""));
            }
            return optionId.isEmpty() ? cancelledOutcome() : selectedOutcome(optionId);
        });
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

    private ObjectNode selectedOutcome(String optionId) {
        ObjectNode result = objectMapper.createObjectNode();
        ObjectNode outcome = objectMapper.createObjectNode();
        outcome.put("outcome", "selected");
        outcome.put("optionId", optionId);
        result.set("outcome", outcome);
        return result;
    }

    private ObjectNode cancelledOutcome() {
        ObjectNode result = objectMapper.createObjectNode();
        ObjectNode outcome = objectMapper.createObjectNode();
        outcome.put("outcome", "cancelled");
        result.set("outcome", outcome);
        return result;
    }
}