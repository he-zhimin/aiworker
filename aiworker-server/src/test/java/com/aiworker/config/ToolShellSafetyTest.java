package com.aiworker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the project-profile tools against shell re-introduction.
 *
 * <p>{@code git_ops}, {@code build_check} and the PR providers take values from
 * operator-managed project profiles (repo URL, branch, build command). Those
 * values must reach the OS as argument arrays — never by string-concatenating
 * a shell command — or a misconfigured profile becomes command injection.
 * Windows {@code .cmd} shims are spawned directly (JDK 21 accepts them), so no
 * {@code cmd.exe} wrapper is needed either.
 */
class ToolShellSafetyTest {

    private static final List<Path> GUARDED_FILES = List.of(
            Path.of("src", "main", "java", "com", "aiworker", "tool", "builtin", "GitTool.java"),
            Path.of("src", "main", "java", "com", "aiworker", "tool", "builtin", "BuildTool.java"));

    private static final Path PR_PACKAGE = Path.of(
            "src", "main", "java", "com", "aiworker", "codeproject", "pr");

    private static final List<String> SHELL_TOKENS = List.of(
            "cmd.exe",
            "/bin/sh",
            "sh -c",
            "bash -c",
            "Runtime.getRuntime");

    @Test
    @DisplayName("profile-driven tools never go through a shell")
    void profileToolsUseArgumentArraysOnly() throws IOException {
        List<Path> files = new ArrayList<>(GUARDED_FILES);
        assertTrue(Files.isDirectory(PR_PACKAGE), "missing " + PR_PACKAGE.toAbsolutePath());
        try (var stream = Files.list(PR_PACKAGE)) {
            stream.filter(p -> p.toString().endsWith(".java")).forEach(files::add);
        }

        List<String> violations = new ArrayList<>();
        for (Path file : files) {
            assertTrue(Files.isRegularFile(file), "missing guarded file " + file.toAbsolutePath());
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                for (String token : SHELL_TOKENS) {
                    if (line.contains(token)) {
                        violations.add(file + ":" + (i + 1)
                                + " routes through a shell ('" + token + "')");
                    }
                }
            }
        }

        assertTrue(violations.isEmpty(),
                "Profile-driven tools must spawn processes directly (no shell):\n"
                        + String.join("\n", violations));
    }
}
