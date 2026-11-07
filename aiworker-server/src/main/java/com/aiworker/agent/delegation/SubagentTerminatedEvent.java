package com.aiworker.agent.delegation;

/**
 * Fired by {@link SubagentRegistry} when a sub-agent reaches a terminal status
 * ({@code completed} / {@code interrupted} / {@code stale} / {@code timeout}).
 *
 * <p>A {@code @Async} listener updates the persisted row ({@code status},
 * {@code ended_at}, optional {@code result}). The row is created on
 * {@link SubagentStartedEvent}; the terminal update is an upsert keyed on
 * {@code subagent_id} so a restart that replays a registry record is safe.
 *
 * @param subagentId stable business id of the terminating sub-agent
 * @param status     terminal status value
 * @param result     best-effort terminal result text (may be null)
 */
public record SubagentTerminatedEvent(String subagentId, String status, String result) {
}