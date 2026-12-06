package com.aiworker.common.process;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * PATH bootstrap for child processes that need Node.js / {@code npx}.
 * <p>
 * Desktop- or IDE-launched JVMs often do not inherit the user's shell PATH,
 * so a spawned {@code npx}/{@code node} fails with "command not found". Both
 * the ACP stdio client and the MCP stdio transport need the same well-known
 * install directories; keeping them in one place stops the heuristics from
 * drifting apart.
 * <p>
 * These are fallbacks only: an existing PATH entry always wins, and a
 * candidate is appended only when the directory actually exists.
 */
public final class ProcessPathHelper {

    private ProcessPathHelper() {}

    /** Append the discovered Node.js directories to {@code PATH}/{@code Path}. */
    public static void enrichPath(Map<String, String> env) {
        String current = env.getOrDefault("PATH", env.getOrDefault("Path", ""));
        StringBuilder enriched = new StringBuilder(current);
        for (String candidate : candidates()) {
            if (current.contains(candidate)) continue;
            if (Files.isDirectory(Path.of(candidate))) {
                enriched.append(File.pathSeparator).append(candidate);
            }
        }
        String nvmBin = nvmVersionBin();
        if (nvmBin != null && !current.contains(nvmBin)) {
            enriched.append(File.pathSeparator).append(nvmBin);
        }
        String finalPath = enriched.toString();
        env.put("PATH", finalPath);
        if (env.containsKey("Path")) {
            env.put("Path", finalPath);
        }
    }

    /** Well-known Node.js install dirs, deduped and platform-safe. */
    public static List<String> candidates() {
        LinkedHashSet<String> dirs = new LinkedHashSet<>();
        String home = System.getProperty("user.home", "");
        String appData = System.getenv("APPDATA");
        dirs.add("/usr/local/bin");
        dirs.add("/opt/homebrew/bin");
        if (!home.isEmpty()) dirs.add(home + "/.nvm/current/bin");
        dirs.add("/usr/bin");
        add(dirs, System.getenv("NVM_SYMLINK"));
        add(dirs, System.getenv("NVM_HOME"));
        if (appData != null) add(dirs, appData + "\\npm");
        dirs.add("C:\\Program Files\\nodejs");
        if (!home.isEmpty()) {
            dirs.add(home + "/.local/share/pnpm");
            dirs.add(home + "/Library/pnpm");
            dirs.add(home + "/.volta/bin");
            dirs.add(home + "/.fnm/current/bin");
        }
        return List.copyOf(dirs);
    }

    /** Newest installed nvm version's bin dir, when nvm keeps versioned dirs. */
    private static String nvmVersionBin() {
        String nvmDir = System.getenv("NVM_DIR");
        if (nvmDir == null || nvmDir.isBlank()) {
            String home = System.getProperty("user.home", "");
            if (home.isEmpty()) return null;
            nvmDir = home + "/.nvm";
        }
        Path root = Path.of(nvmDir, "versions", "node");
        if (!Files.isDirectory(root)) return null;
        try (var stream = Files.list(root)) {
            return stream.filter(Files::isDirectory)
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()))
                    .map(d -> d.resolve("bin").toString())
                    .findFirst()
                    .orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    private static void add(LinkedHashSet<String> dirs, String candidate) {
        if (candidate != null && !candidate.isBlank()) {
            dirs.add(candidate);
        }
    }
}
