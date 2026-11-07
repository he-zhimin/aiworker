package com.aiworker.agent.delegation;

import java.time.LocalDateTime;

/**
 * Fired by {@link SubagentRegistry} when a sub-agent is registered.
 *
 * <p>A {@code @Async} listener persists the record to {@code aiworker_subagent} off
 * the hot path; the in-memory registry is mutated synchronously first so the
 * operator API and heartbeat keep working even if persistence lags.
 *
 * @param record the live registry record (atomic fields must be read eagerly —
 *               the listener snapshots the plain values at event time)
 */
public record SubagentStartedEvent(SubagentRegistry.SubagentRecord record) {

    /** Snapshot the fields we persist, in the event thread. */
    public LocalDateTime startedAt() {
        return java.time.LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(record.startedAt()),
                java.time.ZoneId.systemDefault());
    }
}