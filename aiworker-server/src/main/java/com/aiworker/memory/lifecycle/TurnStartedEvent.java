package com.aiworker.memory.lifecycle;

/**
 * Published after prefetchAll completes, before the LLM call.
 *
 * @param context the turn context
 * @author aiworker Team
 */
public record TurnStartedEvent(TurnContext context) {}
