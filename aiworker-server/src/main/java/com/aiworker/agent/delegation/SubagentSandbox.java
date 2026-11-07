package com.aiworker.agent.delegation;

import java.util.Set;

/**
 * Explicit isolation contract for one delegated child run (P1-2 完整版).
 *
 * <p>The sandbox is created on the dispatching thread and carried into the
 * child graph's initial state, so tool guards that read it survive executor /
 * virtual-thread hops — unlike a thread-confined {@code DelegationContext}
 * stack, which is empty on a fresh thread. It is the authoritative source of
 * the child's deny-tool set and tree identity while the child runs.
 *
 * <p>Isolation is the default: the child gets its own conversation (already
 * true in {@code AgentService#chat*}), its own deny set, and never writes back
 * into the parent's message view. Sharing is opt-in via
 * {@link #shareAbort()}; callers that do not set it get the safe default.
 *
 * @param depth               1-based tree depth; 0 = top level
 * @param parentConversationId conversation that spawned the child
 * @param rootConversationId   human-facing conversation for the whole tree
 * @param subagentId           stable id of this delegated layer
 * @param deniedTools          tools this child may not call
 * @param shareAbort           when true, the child's abort is linked to the
 *                             parent's (default false = independent abort)
 */
public record SubagentSandbox(
        int depth,
        String parentConversationId,
        String rootConversationId,
        String subagentId,
        Set<String> deniedTools,
        boolean shareAbort) {

    public SubagentSandbox {
        deniedTools = deniedTools == null ? Set.of() : Set.copyOf(deniedTools);
    }

    /** Build a sandbox from the ambient delegation frame. */
    public static SubagentSandbox from(SubagentRunContext ctx) {
        if (ctx == null) {
            return root();
        }
        return new SubagentSandbox(ctx.depth(), ctx.parentConversationId(),
                ctx.rootConversationId(), ctx.currentSubagentId(), ctx.deniedTools(), false);
    }

    /** The top-level sandbox (not delegated). */
    public static SubagentSandbox root() {
        return new SubagentSandbox(0, null, null, null, Set.of(), false);
    }

    /** True when this sandbox represents a delegated layer. */
    public boolean isDelegated() {
        return depth > 0;
    }
}