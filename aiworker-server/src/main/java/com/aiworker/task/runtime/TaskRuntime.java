package com.aiworker.task.runtime;

/**
 * Uniform read adapter over one kind of task storage.
 *
 * <p>Implementations translate a native task table (plan steps, team tasks, and
 * any future source) into a {@link TaskGraphView}. This is the seam the plan
 * ("步骤三") asked for: callers traverse "node + dependency + artifact + state"
 * without branching on the source taxonomy.
 *
 * <p>Read-only by design — writes stay with the owning service (which knows its
 * own transition rules, leases and approval gates). Keeping the runtime
 * read-only avoids a second write path that could bypass those invariants.
 */
public interface TaskRuntime {

    /** Stable source key, e.g. {@code plan} / {@code team}. */
    String sourceType();

    /**
     * Load the graph for one owner (plan id / team id).
     *
     * @return the graph; empty node list when the owner has no tasks
     * @throws IllegalArgumentException when the owner does not exist
     */
    TaskGraphView load(Long ownerId);
}