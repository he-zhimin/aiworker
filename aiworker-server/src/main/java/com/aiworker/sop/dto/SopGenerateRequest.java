package com.aiworker.sop.dto;

/**
 * Generate a SOP draft from a natural-language description and/or source text.
 */
public record SopGenerateRequest(String name, String description, String content) {
}