package com.aiworker.wiki.okf.dto;

import java.util.List;

/**
 * Lightweight concept projection returned by export preview and concept
 * search. {@code pageId} is a string so 19-digit snowflake ids survive JSON
 * round-trips through JavaScript clients.
 */
public record OkfConceptCard(
        String pageId,
        String conceptId,
        String slug,
        String title,
        String type,
        String pageType,
        String folder,
        String description,
        List<String> links,
        List<String> aliases,
        List<String> citations,
        double score
) {
}