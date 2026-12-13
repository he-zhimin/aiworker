package com.aiworker.tool.document;

import com.aiworker.config.StorageLocations;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Matcher;

/**
 * Resolves a user-pasted generated-file download link
 * ({@code /api/v1/files/generated/{id}}) back to a local file so tools such as
 * {@code read_file} / {@code extract_document_text} can consume an artifact the
 * assistant produced earlier in the conversation.
 */
@Slf4j
public final class GeneratedFileUrlResolver {

    private GeneratedFileUrlResolver() {
    }

    /**
     * Materialize the bytes behind a generated-file URL into a stable local
     * file and return its path. Returns {@code null} when the input is not a
     * generated-file URL, the id is unknown/expired, or writing fails.
     */
    public static Path resolve(String input, GeneratedFileCache cache) {
        if (input == null || cache == null) return null;
        Matcher matcher = GeneratedFileCache.GENERATED_URL_PATTERN.matcher(input);
        if (!matcher.find()) return null;

        String id = matcher.group(1);
        Optional<GeneratedFileCache.Entry> entry = cache.get(id);
        if (entry.isEmpty()) {
            log.warn("[GeneratedFileUrlResolver] Unknown or expired generated file id={}", id);
            return null;
        }

        String filename = sanitize(entry.get().filename(), id);
        Path dir = StorageLocations.resolve("generated-files");
        Path target = dir.resolve(id + "-" + filename);
        try {
            Files.createDirectories(dir);
            byte[] bytes = entry.get().bytes();
            if (!Files.exists(target) || Files.size(target) != bytes.length) {
                Files.write(target, bytes);
            }
            return target;
        } catch (IOException e) {
            log.warn("[GeneratedFileUrlResolver] Failed to materialize id={}: {}", id, e.toString());
            return null;
        }
    }

    private static String sanitize(String filename, String fallback) {
        if (filename == null || filename.isBlank()) return fallback;
        try {
            String base = Path.of(filename).getFileName().toString();
            return base.replaceAll("[\\\\/:*?\"<>|]", "_");
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
