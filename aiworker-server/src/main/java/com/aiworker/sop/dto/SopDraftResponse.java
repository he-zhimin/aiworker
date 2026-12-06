package com.aiworker.sop.dto;

import java.util.List;

/**
 * A generated SOP draft. {@code fallback} is true when the LLM was
 * unavailable/timed out and the platform produced a minimal runnable graph.
 */
public record SopDraftResponse(
        String name,
        String description,
        List<String> triggerIntents,
        SopGraph graph,
        SopValidationResult validation,
        List<String> warnings,
        boolean fallback
) {
}