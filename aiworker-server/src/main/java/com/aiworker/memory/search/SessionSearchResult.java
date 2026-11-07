package com.aiworker.memory.search;

import java.time.LocalDateTime;

/**
 * Session search result — a matched message from conversation history.
 *
 * @author aiworker Team
 */
public record SessionSearchResult(
        String conversationId,
        String title,
        String snippet,
        String role,
        LocalDateTime time,
        double relevance
) {
}
