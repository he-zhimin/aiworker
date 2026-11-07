package com.aiworker.memory.lifecycle;

/**
 * Published after syncAll completes for a turn.
 *
 * @param context        the turn context
 * @param assistantReply the LLM response text
 * @author aiworker Team
 */
public record TurnCompletedEvent(TurnContext context, String assistantReply) {}
