package com.aiworker.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the shipped configuration against environment leakage.
 *
 * <p>Scenario-specific facts (intranet GitLab hosts, build-machine paths,
 * personal install directories) must arrive through environment variables or
 * profile files at deploy time. Anything committed under
 * {@code src/main/resources/application*.yml} has to stay generic, so a scan of
 * the raw text — comments included — must find no private IPv4 range and no
 * Windows drive-letter path.
 */
class ConfigHygieneTest {

    /** RFC1918 ranges; loopback and TEST-NET examples stay allowed. */
    private static final Pattern PRIVATE_IPV4 = Pattern.compile(
            "\\b(10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"
                    + "|192\\.168\\.\\d{1,3}\\.\\d{1,3}"
                    + "|172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})\\b");

    /** "D:/..." or "C:\\..." but not the "://" inside URLs. */
    private static final Pattern WINDOWS_DRIVE = Pattern.compile(
            "(?<![A-Za-z0-9])[A-Za-z]:[\\\\/]");

    @Test
    @DisplayName("application*.yml contains no private IPs or drive-letter paths")
    void shippedConfigStaysEnvironmentAgnostic() throws IOException {
        Path resources = Path.of("src", "main", "resources");
        List<Path> configs;
        try (Stream<Path> files = Files.list(resources)) {
            configs = files
                    .filter(ConfigHygieneTest::isShippedConfig)
                    .sorted()
                    .toList();
        }
        assertFalse(configs.isEmpty(),
                "expected application*.yml under " + resources.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        for (Path file : configs) {
            scanFile(file, violations);
        }

        assertTrue(violations.isEmpty(),
                "Shipped config must not carry environment-specific values:\n"
                        + String.join("\n", violations));
    }

    /**
     * Deployment docs are the copy-paste surface operators follow, so they get
     * the same hygiene rules as shipped config: examples must use documentation
     * ranges (203.0.113.0/24) and generic path placeholders, never a real
     * intranet host or a developer machine path.
     */
    @Test
    @DisplayName("deployment docs contain no private IPs or drive-letter paths")
    void deploymentDocsStayEnvironmentAgnostic() throws IOException {
        Path repoRoot = Path.of("..");
        List<Path> docs = new ArrayList<>();
        try (Stream<Path> files = Files.list(repoRoot.resolve("docs"))) {
            files.filter(p -> p.getFileName().toString().endsWith(".md"))
                    .filter(Files::isRegularFile)
                    .forEach(docs::add);
        }
        for (String sub : List.of("deploy", "examples")) {
            Path dir = repoRoot.resolve("docs").resolve(sub);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> files = Files.walk(dir)) {
                files.filter(Files::isRegularFile)
                        .filter(ConfigHygieneTest::isTextDoc)
                        .forEach(docs::add);
            }
        }
        Path envExample = repoRoot.resolve(".env.example");
        if (Files.isRegularFile(envExample)) docs.add(envExample);

        assertFalse(docs.isEmpty(), "expected deployment docs under " + repoRoot.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        for (Path file : docs) {
            scanFile(file, violations);
        }

        assertTrue(violations.isEmpty(),
                "Deployment docs must not carry environment-specific values "
                        + "(use 203.0.113.x and path placeholders):\n"
                        + String.join("\n", violations));
    }

    private static void scanFile(Path file, List<String> violations) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            collect(file, i + 1, lines.get(i), PRIVATE_IPV4,
                    "private IPv4 address", violations);
            collect(file, i + 1, lines.get(i), WINDOWS_DRIVE,
                    "Windows drive path", violations);
        }
    }

    private static boolean isTextDoc(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".md") || name.endsWith(".sql")
                || name.endsWith(".yml") || name.endsWith(".yaml");
    }

    private static boolean isShippedConfig(Path path) {
        String name = path.getFileName().toString();
        return name.startsWith("application")
                && (name.endsWith(".yml") || name.endsWith(".yaml"));
    }

    private static void collect(Path file, int lineNo, String line, Pattern pattern,
                                String label, List<String> violations) {
        Matcher matcher = pattern.matcher(line);
        while (matcher.find()) {
            violations.add(file + ":" + lineNo
                    + " contains " + label + " '" + matcher.group() + "'");
        }
    }
}