package com.aiworker.memory.service;

/**
 * A candidate that was adopted into MEMORY.md during a dream.
 *
 * @author aiworker Team
 */
public record PromotedEntry(
        Long recallId,
        String filename,
        String snippetPreview,
        double score
) {}
