package com.aiworker.wiki.okf.dto;

import java.util.List;

/**
 * Concept-first retrieval preview: direct concept hits plus their 1-hop
 * neighbours so a caller can judge whether expanding into chunk retrieval is
 * worthwhile.
 */
public record OkfSearchResult(
        String query,
        List<OkfConceptCard> concepts,
        List<OkfConceptCard> related
) {
}