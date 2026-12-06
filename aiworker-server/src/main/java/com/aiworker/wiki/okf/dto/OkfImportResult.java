package com.aiworker.wiki.okf.dto;

import java.util.List;

/**
 * Result of importing one OKF bundle. A single bad concept never aborts the
 * rest of the bundle — its error is appended to {@code errors}.
 */
public record OkfImportResult(
        int total,
        int created,
        int updated,
        int skipped,
        List<String> conceptIds,
        List<String> errors
) {
    public static OkfImportResult empty() {
        return new OkfImportResult(0, 0, 0, 0, List.of(), List.of());
    }
}