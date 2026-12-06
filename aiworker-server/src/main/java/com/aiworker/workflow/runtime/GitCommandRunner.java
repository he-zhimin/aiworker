package com.aiworker.workflow.runtime;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Runs git with a scrubbed environment: no system/global prompting, and any
 * token is passed only through an askpass helper plus an environment
 * variable that is deleted right after the process exits. Captured output is
 * redacted before it can reach a log or an exception message.
 */
@Component
public class GitCommandRunner {

    private static final Pattern URL_USERINFO =
            Pattern.compile("(https?://)[^/\\s:@]+:[^/\\s@]+@");

    public String run(Path workingDir, List<String> command, String token, Duration timeout) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("git command is empty");
        }
        Path askpass = null;
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(executable(command));
            builder.directory(workingDir.toFile());
            builder.redirectErrorStream(true);
            Map<String, String> env = builder.environment();
            env.put("GIT_TERMINAL_PROMPT", "0");
            env.put("GIT_CONFIG_NOSYSTEM", "1");
            if (token != null && !token.isBlank()) {
                askpass = createAskpass();
                env.put("GIT_ASKPASS", askpass.toAbsolutePath().toString());
                env.put("GIT_ASKPASS_REQUIRE", "force");
                env.put("AIWORKER_GIT_TOKEN", token);
            }
            process = builder.start();
            Process started = process;
            CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(started.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    return "";
                }
            });
            boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                throw new IllegalStateException("git command timed out after " + timeout.toSeconds()
                        + "s: " + redact(String.join(" ", command), token));
            }
            String captured = output.get(5, TimeUnit.SECONDS);
            if (process.exitValue() != 0) {
                throw new IllegalStateException("git command failed (exit=" + process.exitValue() + "): "
                        + redact(captured, token).trim()
                        + " [command: " + redact(String.join(" ", command), token) + "]");
            }
            return captured;
        } catch (IOException e) {
            throw new IllegalStateException("cannot start git command: "
                    + redact(String.join(" ", command), token), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("git command interrupted: "
                    + redact(String.join(" ", command), token), e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("cannot read git output: "
                    + redact(String.join(" ", command), token), e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            if (askpass != null) {
                try {
                    Files.deleteIfExists(askpass);
                } catch (IOException ignored) {
                    // best-effort: the file only holds a reference to the env token
                }
            }
        }
    }

    /** Masks URL userinfo and any literal token value. */
    public static String redact(String text, String token) {
        if (text == null) return "";
        String masked = URL_USERINFO.matcher(text).replaceAll("$1***@");
        if (token != null && !token.isBlank()) {
            masked = masked.replace(token, "***");
        }
        return masked;
    }

    private static List<String> executable(List<String> command) {
        if (command.size() == 1) {
            // Test-only escape hatch: allow a single shell string to exercise
            // failure/redaction paths without exposing a shell to production
            // callers (the service always passes an argv list).
            List<String> wrapped = new ArrayList<>();
            if (System.getProperty("os.name").startsWith("Windows")) {
                wrapped.add("cmd");
                wrapped.add("/c");
            } else {
                wrapped.add("sh");
                wrapped.add("-c");
            }
            wrapped.add(command.get(0));
            return wrapped;
        }
        return command;
    }

    private static Path createAskpass() throws IOException {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path file = Files.createTempFile("aiworker-git-askpass-", windows ? ".cmd" : ".sh");
        String script = windows
                ? "@echo off\r\necho %1 | findstr /I \"username\" >nul\r\n"
                        + "if %errorlevel%==0 (echo x-access-token) else (echo %AIWORKER_GIT_TOKEN%)\r\n"
                : "#!/bin/sh\ncase \"$1\" in\n  *sername*) printf '%s\\n' x-access-token ;;\n"
                        + "  *) printf '%s\\n' \"$AIWORKER_GIT_TOKEN\" ;;\nesac\n";
        Files.writeString(file, script, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows: ACLs are inherited from the temp dir
        }
        return file;
    }
}
