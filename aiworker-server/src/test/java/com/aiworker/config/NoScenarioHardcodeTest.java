package com.aiworker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the repository against scenario-specific facts sneaking back in.
 *
 * <p>The generic project-profile model replaced the former global scenario wiring
 * (single repo, fixed GitLab host, fixed toolchain, hardcoded branch). These tokens
 * mark a regression: if one reappears outside the historical-plan allowlist,
 * someone reintroduced a deployment fact where a configurable profile belongs.
 *
 * <p>Scope: main sources, main resources, docs, UI sources, scripts and the root
 * deploy files. Historical planning docs under {@code docs/superpowers/} and the
 * migration note {@code docs/deploy/scenario-config.md} are allowlisted because
 * they intentionally quote the old keys when describing the migration.
 */
class NoScenarioHardcodeTest {

    private static final List<String> FORBIDDEN_TOKENS = List.of(
            "ai-coding.srm",
            "AI_CODING_SRM",
            "sdk-project",
            "10.1.3.232",
            "D:/repos",
            "D:\\repos",
            "Software Install Package");

    /** Path fragments (normalized with '/') that are intentionally excluded. */
    private static final List<String> ALLOWLISTED_PATHS = List.of(
            "/config/NoScenarioHardcodeTest.java",
            "/docs/superpowers/",
            "/docs/deploy/scenario-config.md");

    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".java", ".md", ".yml", ".yaml", ".json", ".sql", ".ts", ".vue", ".js",
            ".ps1", ".bat", ".sh", ".properties", ".example", ".xml", ".html", ".css");

    private static final List<String> SKIP_DIRS = List.of(
            "/target/", "/node_modules/", "/dist/", "/.git/", "/logs/", "/data/", "/tmp/", "/.idea/");

    @Test
    @DisplayName("repository text files carry no scenario/deployment-specific tokens")
    void noScenarioTokens() throws IOException {
        Path moduleRoot = Path.of("").toAbsolutePath().normalize();
        Path repoRoot = moduleRoot.getParent();
        List<Path> roots = List.of(
                moduleRoot.resolve("src/main/java"),
                moduleRoot.resolve("src/main/resources"),
                repoRoot.resolve("docs"),
                repoRoot.resolve("aiworker-ui/src"),
                repoRoot.resolve("scripts"),
                repoRoot.resolve(".env.example"),
                repoRoot.resolve("docker-compose.yml"));

        List<String> violations = new ArrayList<>();
        for (Path root : roots) {
            scan(root, violations);
        }

        assertTrue(violations.isEmpty(),
                "Repository must not hardcode scenario facts "
                        + "(configure them via business-domain code project profiles):\n"
                        + String.join("\n", violations));
    }

    private void scan(Path root, List<String> violations) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        if (Files.isRegularFile(root)) {
            scanFile(root, violations);
            return;
        }
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String normalized = file.toString().replace('\\', '/');
                if (SKIP_DIRS.stream().anyMatch(normalized::contains)) {
                    continue;
                }
                if (!hasTextExtension(file)) {
                    continue;
                }
                scanFile(file, violations);
            }
        }
    }

    private void scanFile(Path file, List<String> violations) throws IOException {
        String normalized = file.toString().replace('\\', '/');
        if (ALLOWLISTED_PATHS.stream().anyMatch(normalized::contains)) {
            return;
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            for (String token : FORBIDDEN_TOKENS) {
                if (line.contains(token)) {
                    violations.add(file + ":" + (i + 1)
                            + " contains scenario token '" + token + "'");
                }
            }
        }
    }

    private static boolean hasTextExtension(Path file) {
        String name = file.getFileName().toString().toLowerCase();
        return TEXT_EXTENSIONS.stream().anyMatch(name::endsWith);
    }
}