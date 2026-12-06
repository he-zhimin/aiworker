package com.aiworker.tool.guard.model;

import java.util.Map;

/**
 * Standard tool invocation context shared by every Guardian.
 * <p>
 * The {@code workspaceId} field was added so that {@code ApprovalGrantResolver}
 * can scope grant lookups by workspace without forcing a DB query inside the
 * resolver. Callers that already know the workspace pass it explicitly via
 * {@link #of(String, Map, String, String, String, String, String, Long)}.
 * Legacy callers using {@link #of(String, String, String, String)} receive
 * {@code workspaceId = null}; the resolver then conservatively falls back to
 * the existing human-approval path.
 */
public record ToolInvocationContext(
        String toolName,
        Map<String, Object> parameters,
        String rawArguments,
        String conversationId,
        String agentId,
        String channelType,
        String userId,
        Long workspaceId,
        String workspaceBasePath,
        Long userMessageId,
        String runId,
        String traceId,
        String toolCallId
) {

    public ToolInvocationContext(String toolName, Map<String, Object> parameters, String rawArguments,
                                 String conversationId, String agentId, String channelType,
                                 String userId, Long workspaceId, String workspaceBasePath) {
        this(toolName, parameters, rawArguments, conversationId, agentId, channelType, userId,
                workspaceId, workspaceBasePath, null, null, null, null);
    }

    /**
     * Legacy factory: workspaceId resolved lazily downstream (sets {@code null} here).
     * Kept verbatim so existing call sites and tests continue to compile.
     */
    public static ToolInvocationContext of(String toolName, String rawArguments,
                                           String conversationId, String agentId) {
        return new ToolInvocationContext(
                toolName, Map.of(), rawArguments, conversationId, agentId,
                null, null, null, null);
    }

    /**
     * Full factory: preferred path used by {@code ToolExecutionExecutor.evaluateGuard()}
     * once {@code WorkspaceLookupCache.resolveByConversation(...)} has resolved the
     * workspace.
     */
    public static ToolInvocationContext of(String toolName, Map<String, Object> parameters,
                                           String rawArguments, String conversationId,
                                           String agentId, String channelType, String userId,
                                           Long workspaceId) {
        return new ToolInvocationContext(
                toolName,
                parameters != null ? parameters : Map.of(),
                rawArguments, conversationId, agentId,
                channelType, userId, workspaceId, null);
    }

    public static ToolInvocationContext of(String toolName, Map<String, Object> parameters,
                                           String rawArguments, String conversationId,
                                           String agentId, String channelType, String userId,
                                           Long workspaceId, Long userMessageId, String runId,
                                           String traceId, String toolCallId) {
        return new ToolInvocationContext(toolName, parameters != null ? parameters : Map.of(),
                rawArguments, conversationId, agentId, channelType, userId, workspaceId,
                null, userMessageId, runId, traceId, toolCallId);
    }

    /**
     * Return a copy carrying the active workspace base path. Used by the guard
     * engine so a guardian can enforce the workspace filesystem boundary (e.g.
     * refuse a shell command that escapes it or deletes its root) <em>before</em>
     * the approval prompt, rather than only at execution time.
     */
    public ToolInvocationContext withWorkspaceBasePath(String basePath) {
        return new ToolInvocationContext(
                toolName, parameters, rawArguments, conversationId, agentId,
                channelType, userId, workspaceId, basePath, userMessageId, runId, traceId, toolCallId);
    }
}
