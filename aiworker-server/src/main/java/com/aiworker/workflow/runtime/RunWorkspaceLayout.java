package com.aiworker.workflow.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Resolves client-supplied relative paths against a run workspace without
 * allowing absolute paths, {@code ..} segments, symlinks or escape via a
 * symlinked ancestor.
 */
public final class RunWorkspaceLayout {

    private RunWorkspaceLayout() {
    }

    public static Path resolveContained(Path root, String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("path_blank");
        }
        Path relative;
        try {
            relative = Path.of(relativePath);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("path_invalid:" + relativePath, e);
        }
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("path_absolute:" + relativePath);
        }
        for (Path segment : relative) {
            if ("..".equals(segment.toString())) {
                throw new IllegalArgumentException("path_traversal:" + relativePath);
            }
        }
        Path rootAbsolute = root.toAbsolutePath().normalize();
        Path candidate = rootAbsolute.resolve(relative).normalize();
        if (!candidate.startsWith(rootAbsolute) || candidate.equals(rootAbsolute)) {
            throw new IllegalArgumentException("path_escape:" + relativePath);
        }
        return candidate;
    }

    public static Path resolveExistingFile(Path root, String relativePath) {
        Path candidate = resolveContained(root, relativePath);
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("path_missing:" + relativePath);
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new IllegalArgumentException("path_symlink:" + relativePath);
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.startsWith(root.toRealPath())) {
                throw new IllegalArgumentException("path_escape:" + relativePath);
            }
            if (!Files.isRegularFile(real)) {
                throw new IllegalArgumentException("path_not_file:" + relativePath);
            }
            return real;
        } catch (IOException e) {
            throw new IllegalArgumentException("path_unreadable:" + relativePath, e);
        }
    }
}
