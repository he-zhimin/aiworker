package com.aiworker.sop.dto;

import java.util.List;

/**
 * Structural validation outcome for a SOP graph. {@code valid} is true only
 * when {@code errors} is empty; warnings do not block publishing.
 */
public record SopValidationResult(boolean valid, List<String> errors, List<String> warnings) {

    public static SopValidationResult ok(List<String> warnings) {
        return new SopValidationResult(true, List.of(), warnings == null ? List.of() : warnings);
    }

    public static SopValidationResult failed(List<String> errors, List<String> warnings) {
        return new SopValidationResult(false, errors, warnings == null ? List.of() : warnings);
    }
}