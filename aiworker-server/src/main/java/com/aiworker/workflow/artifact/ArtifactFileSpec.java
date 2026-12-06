package com.aiworker.workflow.artifact;

import java.util.Locale;

/**
 * Declared file artifact. {@code path} is relative to the run workspace root.
 */
public record ArtifactFileSpec(String path, String contentType, boolean required) {

    public static String inferContentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String extension = dot < 0 ? "" : lower.substring(dot);
        return switch (extension) {
            case ".json" -> "application/json";
            case ".md" -> "text/markdown";
            case ".txt" -> "text/plain";
            case ".html", ".htm" -> "text/html";
            case ".css" -> "text/css";
            case ".js" -> "application/javascript";
            case ".csv" -> "text/csv";
            case ".xml" -> "application/xml";
            case ".yaml", ".yml" -> "application/yaml";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".gif" -> "image/gif";
            case ".svg" -> "image/svg+xml";
            case ".pdf" -> "application/pdf";
            default -> "application/octet-stream";
        };
    }
}
