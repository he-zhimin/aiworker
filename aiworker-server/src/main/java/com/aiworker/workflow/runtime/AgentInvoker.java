package com.aiworker.workflow.runtime;

/**
 * SPI for "render prompt → run agent → return text response". Kept thin so
 * unit tests can stub agent execution without booting the full StateGraph
 * runtime. Production binding lives in {@link DefaultAgentInvoker} and
 * delegates to {@code AgentService.chatWithUsage(...)}.
 */
public interface AgentInvoker {

    /**
     * Invoke the resolved agent with {@code prompt} and return the agent's
     * final response text. {@code conversationId} is the ephemeral conversation
     * id created per workflow step — the runner generates this so each step
     * has its own conversational scope.
     */
    String invoke(long agentId, String prompt, String conversationId);

    /**
     * Usage-aware variant used by the workflow runtime for telemetry and cost
     * attribution. Default keeps legacy implementors source-compatible by
     * returning the plain content with zero usage.
     */
    default AgentInvocation invokeWithUsage(long agentId, String prompt, String conversationId) {
        String content = invoke(agentId, prompt, conversationId);
        return new AgentInvocation(content, 0, 0, 0, 0, 0, null, null);
    }

    /**
     * Resolve a workspace-scoped agent name to its id. Returns {@code null}
     * when the agent does not exist or is disabled.
     */
    Long resolveAgentId(long workspaceId, String agentName);
}
