package com.aiworker.agent.delegation;

/**
 * Request-scoped bridge between {@code AgentService}'s delegated entry points
 * and the child graph's initial state.
 *
 * <p>Mirrors {@code ChatOriginHolder}: the sandbox is set on the dispatching
 * thread for the duration of one AgentService call, read by
 * {@code buildInitialState} into {@code state[subagent_sandbox]}, then cleared
 * in {@code finally}. Once it is in graph state the rest of the runtime reads
 * it via the typed accessor, so tool guards no longer depend on a
 * thread-confined delegation stack (which is empty after an executor hop).
 */
public final class SubagentSandboxHolder {

    private static final ThreadLocal<SubagentSandbox> HOLDER = new ThreadLocal<>();

    private SubagentSandboxHolder() {
    }

    /** Set the sandbox for the current AgentService invocation. */
    public static void set(SubagentSandbox sandbox) {
        if (sandbox == null) {
            HOLDER.remove();
        } else {
            HOLDER.set(sandbox);
        }
    }

    /** @return the current invocation's sandbox, or {@code null} when not delegated. */
    public static SubagentSandbox get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}