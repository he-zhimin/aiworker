package com.aiworker.wiki.discovery.dto;

import java.util.List;
import java.util.Map;

/**
 * Operator-facing projection of a discovery suggestion. Snowflake ids are
 * strings so they survive JavaScript JSON round-trips.
 */
public record DiscoverySuggestionView(
        String id,
        String rawId,
        String suggestionType,
        String title,
        String status,
        String reason,
        Map<String, Object> payload,
        List<DiscoverySourceRef> sourceRefs,
        String createdAt
) {
}