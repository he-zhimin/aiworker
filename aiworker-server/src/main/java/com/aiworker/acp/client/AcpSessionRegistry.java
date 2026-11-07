package com.aiworker.acp.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

import com.aiworker.acp.model.AcpEndpointEntity;
import com.aiworker.acp.service.AcpEndpointService;
import com.aiworker.acp.service.AcpRuntimeSupport;

/**
 * ACP session registry — caches live {@link AcpStdioClient} + sessionId
 * per (endpointName, cwd) so multiple prompts can reuse the same
 * agent process / session, avoiding the 5-minute cold-start penalty
 * and the per-request spawn overhead.
 *
 * <p>Key design points:
 * <ul>
 *   <li>One session per (endpoint, cwd) — key built by {@link #defaultKey(String, String)}.</li>
 *   <li>In-flight guard ({@code inFlight}) prevents concurrent prompts on the same session.</li>
 *   <li>Idle TTL (default 10 min) — sessions unused longer are terminated on next access.</li>
 *   <li>Graceful shutdown via {@link #close()} (called from {@code @PreDestroy}).</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AcpSessionRegistry implements AutoCloseable {

    /** Default idle TTL before a cached session is considered stale. */
    private static final long DEFAULT_IDLE_TTL_MS = 10 * 60 * 1000L;

    private final ObjectMapper objectMapper;
    private final AcpEndpointService endpointService;
    private final AcpRuntimeSupport runtimeSupport;

    private final Map<String, SessionHandle> sessions = new ConcurrentHashMap<>();

    /**
     * Session handle — immutable apart from the mutable {@code inFlight}
     * and {@code lastAccessed} fields.
     */
    public static class SessionHandle {
        public final String key;
        public final Long endpointId;
        public final AcpStdioClient client;
        public final String sessionId;
        public final String cwd;
        public final AtomicBoolean inFlight = new AtomicBoolean(false);
        public volatile long lastAccessed = System.currentTimeMillis();

        public SessionHandle(String key, Long endpointId, AcpStdioClient client,
                             String sessionId, String cwd) {
            this.key = key;
            this.endpointId = endpointId;
            this.client = client;
            this.sessionId = sessionId;
            this.cwd = cwd;
        }
    }

    /**
     * Get or create a session for the given endpoint and cwd.
     *
     * @param endpointName  endpoint slug (e.g. "claude-code")
     * @param cwdHint       optional cwd override; {@code null} → resolved via {@link AcpRuntimeSupport}
     * @param keyBuilder    function to compose the map key; default = {@link #defaultKey}
     * @return existing or newly spawned session handle
     */
    public synchronized SessionHandle getOrCreate(String endpointName, String cwdHint,
                                                   BiFunction<String, String, String> keyBuilder) {
        String resolvedCwd = runtimeSupport.resolveCwd(
                endpointService.findByName(endpointName), cwdHint);
        String key = keyBuilder.apply(endpointName, resolvedCwd);

        SessionHandle existing = sessions.get(key);
        if (existing != null) {
            if (isStale(existing)) {
                log.info("[ACP] Cached session stale, terminating: {}", key);
                terminateInternal(existing);
            } else {
                existing.lastAccessed = System.currentTimeMillis();
                log.debug("[ACP] Reusing cached session: {}", key);
                return existing;
            }
        }

        // Spawn new
        log.info("[ACP] Spawning new session for endpoint='{}' cwd='{}'", endpointName, resolvedCwd);
        AcpEndpointEntity endpoint = endpointService.findByName(endpointName);
        if (endpoint == null) {
            throw new IllegalArgumentException("ACP endpoint not found: " + endpointName);
        }
        if (!Boolean.TRUE.equals(endpoint.getEnabled())) {
            throw new IllegalStateException("ACP endpoint disabled: " + endpointName);
        }

        List<String> args = endpointService.parseArgs(endpoint);
        Map<String, String> env = endpointService.parseEnv(endpoint);

        AcpStdioClient client;
        try {
            client = AcpStdioClient.spawn(objectMapper, endpoint.getCommand(), args, env, resolvedCwd);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to spawn ACP endpoint '" + endpointName + "': " + e.getMessage(), e);
        }

        // initialize + session/new
        String sessionId;
        try {
            JsonNode initResp = client.initialize(15_000L);
            int proto = initResp.path("protocolVersion").asInt(-1);
            if (proto != AcpStdioClient.PROTOCOL_VERSION) {
                client.close();
                throw new IllegalStateException("ACP protocol mismatch: agent=" + proto + ", client=" + AcpStdioClient.PROTOCOL_VERSION);
            }
            JsonNode sessionResp = client.newSession(resolvedCwd, 30_000L);
            sessionId = sessionResp.path("sessionId").asText("");
            if (sessionId.isEmpty()) {
                client.close();
                throw new IllegalStateException("ACP session/new returned empty sessionId");
            }
        } catch (Exception e) {
            client.close();
            throw new IllegalStateException("ACP handshake failed for '" + endpointName + "': " + e.getMessage(), e);
        }

        SessionHandle handle = new SessionHandle(key, endpoint.getId(), client, sessionId, resolvedCwd);
        sessions.put(key, handle);
        log.info("[ACP] Session created: key={}, sessionId={}", key, sessionId);
        return handle;
    }

    /**
     * Default key builder: {@code endpointName@cwd}.
     */
    public static String defaultKey(String endpointName, String cwd) {
        return endpointName + "@" + cwd;
    }

    /**
     * Check if session exceeded idle TTL.
     */
    private boolean isStale(SessionHandle h) {
        return System.currentTimeMillis() - h.lastAccessed > DEFAULT_IDLE_TTL_MS;
    }

    /**
     * Mark session as busy (in-flight prompt).
     */
    public void markBusy(String key) {
        SessionHandle h = sessions.get(key);
        if (h != null) {
            h.inFlight.set(true);
            h.lastAccessed = System.currentTimeMillis();
        }
    }

    /**
     * Mark session as idle.
     */
    public void markIdle(String key) {
        SessionHandle h = sessions.get(key);
        if (h != null) {
            h.inFlight.set(false);
            h.lastAccessed = System.currentTimeMillis();
        }
    }

    /**
     * Cancel an in-flight request on the session.
     */
    public void cancel(String key) {
        SessionHandle h = sessions.get(key);
        if (h != null && h.inFlight.get()) {
            log.info("[ACP] Cancelling in-flight request on session: {}", key);
            h.client.cancelAllRequests();
        }
    }

    /**
     * Terminate a specific session (send session/terminate + close client).
     */
    public void terminate(String key) {
        SessionHandle h = sessions.remove(key);
        if (h != null) {
            terminateInternal(h);
        }
    }

    private void terminateInternal(SessionHandle h) {
        log.info("[ACP] Terminating session: {}", h.key);
        try {
            // Best-effort session/terminate
            h.client.sendRequest("session/terminate",
                    objectMapper.createObjectNode().put("sessionId", h.sessionId), 5_000L);
        } catch (Exception ignore) {
            // ignore — we're closing anyway
        }
        h.client.close();
    }

    /**
     * Terminate all cached sessions (called on shutdown).
     */
    @Override
    public void close() {
        log.info("[ACP] Shutting down session registry, terminating {} sessions", sessions.size());
        sessions.values().forEach(this::terminateInternal);
        sessions.clear();
    }
}