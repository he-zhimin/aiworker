package com.aiworker.acp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.acp.model.AcpEndpointEntity;
import com.aiworker.workspace.core.model.WorkspaceEntity;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Shared runtime helpers for ACP code paths.
 *
 * <p>Three responsibilities, all motivated by upstream ACP servers
 * (e.g. {@code @zed-industries/claude-agent-acp}) being strict about
 * inputs and noisy in failure modes:
 *
 * <ul>
 *   <li>{@link #resolveCwd} — pick a non-blank cwd for {@code session/new}.
 *       Zed's ACP Zod schema marks {@code cwd} as a required string and
 *       returns {@code -32602 Invalid params} when it's missing. We
 *       prefer the endpoint's bound workspace {@code base_path} (per-
 *       workspace context) and fall back to the JVM working directory
 *       only as a last resort. Never returns null/blank.</li>
 *
 *   <li>{@link #withClaudeExecutableHint} — pin a working Claude Code
 *       executable for the Claude ACP adapter on Windows, where a stale
 *       npm {@code claude.cmd} shim otherwise makes {@code session/new}
 *       fail with {@code Query closed before response received}.</li>
 *
 *   <li>{@link #translateAuthError} — turn upstream JSON-RPC noise like
 *       {@code "API Error: 403 {...forbidden...}"} into an actionable
 *       hint that names the env var the user actually has to set in
 *       Settings ▸ ACP Endpoints (e.g. {@code ANTHROPIC_API_KEY} for
 *       claude-code, {@code OPENAI_API_KEY} for codex). Returns
 *       {@code null} when the error doesn't smell like an auth failure.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AcpRuntimeSupport {

    private final WorkspaceService workspaceService;

    /**
     * Resolution order (first non-blank wins):
     * <ol>
     *   <li>Caller-provided hint (skill manifest's {@code acp.cwd},
     *       wrapper tool {@code cwd} arg, or explicit override).</li>
     *   <li>Workspace {@code base_path} when the endpoint is bound to a
     *       workspace and the workspace declares one.</li>
     *   <li>{@code System.getProperty("user.dir")} — the JVM working
     *       directory at server launch. Reasonable for a single-user
     *       desktop install, but exposes the server's launch dir to the
     *       upstream agent, which is why it's last.</li>
     * </ol>
     */
    public String resolveCwd(AcpEndpointEntity endpoint, String callerHint) {
        if (callerHint != null && !callerHint.isBlank()) {
            return callerHint;
        }
        if (endpoint != null && endpoint.getWorkspaceId() != null) {
            try {
                WorkspaceEntity ws = workspaceService.getById(endpoint.getWorkspaceId());
                if (ws != null && ws.getBasePath() != null && !ws.getBasePath().isBlank()) {
                    File f = new File(ws.getBasePath());
                    if (f.isDirectory()) return f.getAbsolutePath();
                }
            } catch (Exception e) {
                log.debug("Workspace lookup failed for ACP cwd default (id={}): {}",
                        endpoint.getWorkspaceId(), e.getMessage());
            }
        }
        return System.getProperty("user.dir", ".");
    }

    /**
     * Ensure a Claude ACP child process can start its bundled Claude Code CLI.
     *
     * <p>On Windows the npm shim on PATH ({@code claude.cmd}) is sometimes
     * stale or points at an uninstalled package. The ACP adapter then cannot
     * spawn the CLI and surfaces the opaque JSON-RPC error
     * {@code Query closed before response received} from {@code session/new}.
     * When a real {@code claude.exe} is discoverable next to that shim, pin it
     * through {@code CLAUDE_CODE_EXECUTABLE} so the adapter skips the broken
     * shim entirely.
     *
     * <p>Explicit configuration always wins: a non-blank value in the
     * endpoint env or in the server process env is never overwritten. Callers
     * must pass this method's result to {@code AcpStdioClient.spawn}; the
     * client's credential filter does not remove this variable.
     */
    public Map<String, String> withClaudeExecutableHint(AcpEndpointEntity endpoint,
                                                         Map<String, String> configuredEnv) {
        Map<String, String> env = configuredEnv == null ? new HashMap<>() : new HashMap<>(configuredEnv);
        String explicit = env.get(CLAUDE_EXECUTABLE_ENV);
        if (explicit != null && !explicit.isBlank()) {
            return env;
        }
        // A blank endpoint override would erase the inherited value when
        // AcpStdioClient merges overrides into the child environment.
        if (env.containsKey(CLAUDE_EXECUTABLE_ENV)) {
            env.remove(CLAUDE_EXECUTABLE_ENV);
        }
        if (!isBlank(System.getenv(CLAUDE_EXECUTABLE_ENV))) {
            return env; // inherited value is already visible to the child
        }
        if (!isClaudeAgentEndpoint(endpoint)) {
            return env;
        }
        Path executable = findClaudeExecutable();
        if (executable == null) {
            return env;
        }
        env.put(CLAUDE_EXECUTABLE_ENV, executable.toString());
        log.info("[ACP] Using Claude Code executable {} for endpoint '{}'",
                executable, endpoint.getName());
        return env;
    }

    static final String CLAUDE_EXECUTABLE_ENV = "CLAUDE_CODE_EXECUTABLE";

    private boolean isClaudeAgentEndpoint(AcpEndpointEntity endpoint) {
        if (endpoint == null) return false;
        return lower(endpoint.getName()).contains("claude")
                || lower(endpoint.getCommand()).contains("claude-agent-acp")
                || lower(endpoint.getArgsJson()).contains("claude-agent-acp");
    }

    /**
     * Locate a real Claude Code executable on Windows. Order:
     * <ol>
     *   <li>{@code claude.exe} directly on PATH;</li>
     *   <li>{@code node_modules/@anthropic-ai/claude-code/bin/claude.exe}
     *       next to a {@code claude.cmd} npm shim on PATH;</li>
     *   <li>the same npm-global location under APPDATA / LOCALAPPDATA.</li>
     * </ol>
     * Returns {@code null} on non-Windows hosts or when nothing usable exists.
     */
    static Path findClaudeExecutable() {
        if (!isWindows()) return null;
        String path = System.getenv("PATH");
        if (path != null) {
            for (String rawDir : path.split(Pattern.quote(File.pathSeparator))) {
                String dir = rawDir == null ? "" : rawDir.trim().replace("\"", "");
                if (dir.isEmpty()) continue;
                try {
                    Path dirPath = Paths.get(dir);
                    Path direct = dirPath.resolve("claude.exe");
                    if (isExecutable(direct)) return direct;
                    Path shim = dirPath.resolve("claude.cmd");
                    Path npmExe = shim.getParent()
                            .resolve("node_modules").resolve("@anthropic-ai")
                            .resolve("claude-code").resolve("bin").resolve("claude.exe");
                    if (isExecutable(npmExe)) return npmExe;
                    Path localExe = shim.getParent().resolve("bin").resolve("claude.exe");
                    if (isExecutable(localExe)) return localExe;
                } catch (RuntimeException ignore) {
                    // Ignore malformed PATH entries and keep scanning.
                }
            }
        }
        String appData = System.getenv("APPDATA");
        if (!isBlank(appData)) {
            Path exe = Paths.get(appData, "npm", "node_modules", "@anthropic-ai",
                    "claude-code", "bin", "claude.exe");
            if (isExecutable(exe)) return exe;
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (!isBlank(localAppData)) {
            Path exe = Paths.get(localAppData, "Programs", "@anthropic-ai",
                    "claude-code", "bin", "claude.exe");
            if (isExecutable(exe)) return exe;
        }
        return null;
    }

    private static boolean isExecutable(Path path) {
        try {
            return Files.isRegularFile(path) && Files.isExecutable(path);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * Detect upstream auth errors and emit an actionable hint string.
     * Returns null when the message doesn't match — caller should keep
     * the original error as-is.
     *
     * <p>Heuristic: looks for HTTP-like 401/403 markers OR the words
     * {@code forbidden / unauthorized / not allowed / api key / token}
     * in the original message (case-insensitive). The patterns are loose
     * on purpose — different ACP CLIs phrase auth errors differently
     * and the cost of a false positive (a slightly more verbose error
     * banner) is much smaller than a false negative (user staring at a
     * raw JSON-RPC blob).
     *
     * <p>Special case: a claude-code endpoint returning {@code 403
     * "Request not allowed"} is almost always the keychain-hijack
     * scenario rather than a wrong API key. The third-party
     * {@code @zed-industries/claude-agent-acp} package wraps
     * {@code @anthropic-ai/claude-agent-sdk}, whose auth dispatcher
     * checks the macOS keychain ({@code Claude Code-credentials}) /
     * {@code ~/.claude/credentials.json} BEFORE the
     * {@code ANTHROPIC_API_KEY} env var. So a host that's done
     * {@code claude login} silently shadows whatever API key the user
     * configured in the endpoint env, and Anthropic's API rejects the
     * subscription OAuth token (first-party-only) with the very
     * specific {@code "Request not allowed"} error string. We detect
     * that exact combination and surface the keychain-clearing remedy
     * instead of the generic "set ANTHROPIC_API_KEY" hint, which
     * doesn't apply here.
     */
    public String translateAuthError(AcpEndpointEntity endpoint, String originalMessage) {
        if (originalMessage == null) return null;
        String lower = originalMessage.toLowerCase(Locale.ROOT);
        boolean looksLikeAuth =
                lower.contains("403")
                || lower.contains("401")
                || lower.contains("forbidden")
                || lower.contains("unauthorized")
                || lower.contains("not allowed")
                || lower.contains("invalid api key")
                || lower.contains("invalid token")
                || lower.contains("authenticate");
        if (!looksLikeAuth) return null;

        String name = endpoint != null && endpoint.getName() != null ? endpoint.getName() : "(unknown)";
        String slug = lower(name);
        String command = endpoint != null ? lower(endpoint.getCommand()) : "";

        // Keychain-hijack detection — must come before the generic env-
        // missing branch because both would superficially match.
        boolean keychainHijack = lower.contains("request not allowed")
                && (slug.contains("claude") || command.contains("claude-agent-acp"));
        if (keychainHijack) {
            StringBuilder sb = new StringBuilder();
            sb.append("ACP endpoint '").append(name).append("' upstream auth failed with ");
            sb.append("'Request not allowed' — almost always means the host CLI's OAuth ");
            sb.append("credentials are hijacking the SDK auth path. ");
            sb.append("The Claude Agent SDK reads ~/.claude/ / macOS keychain BEFORE the ");
            sb.append("ANTHROPIC_API_KEY env var, so the API key you configured here is ");
            sb.append("never sent — Anthropic rejects the subscription OAuth token because ");
            sb.append("third-party processes aren't allowed to use it. ");
            sb.append("To fix: ");
            sb.append("(macOS) run `claude logout`, or `security delete-generic-password ");
            sb.append("-s \"Claude Code-credentials\"`; ");
            sb.append("(Linux / Windows) delete ~/.claude/credentials.json. ");
            sb.append("Then click Test connection again. Original: ").append(originalMessage);
            return sb.toString();
        }

        String envVar = expectedAuthEnvVar(endpoint);
        StringBuilder sb = new StringBuilder();
        sb.append("ACP endpoint '").append(name).append("' upstream auth failed. ");
        sb.append("Most likely the endpoint env has no API key. ");
        sb.append("Edit Settings ▸ ACP Endpoints → ").append(name).append(" → env, ");
        if (envVar != null) {
            sb.append("add `{\"").append(envVar).append("\":\"...\"}`");
        } else {
            sb.append("add the appropriate API key for this CLI");
        }
        sb.append(". Note: claude-code / codex / qwen-code refuse OAuth tokens from their host CLIs, ");
        sb.append("so a real API key is required. Original: ").append(originalMessage);
        return sb.toString();
    }

    /**
     * Best-effort guess of the API key env var the upstream CLI expects.
     * Returns null when we don't recognise the endpoint — caller emits a
     * generic "appropriate API key" hint instead.
     */
    public String expectedAuthEnvVar(AcpEndpointEntity endpoint) {
        if (endpoint == null) return null;
        String name = lower(endpoint.getName());
        String command = lower(endpoint.getCommand());
        // Match by name first (slug is the stable identifier); fall back
        // to command keywords for user-defined rows.
        if (name.contains("claude") || command.contains("claude-agent-acp") || command.contains("anthropic")) {
            return "ANTHROPIC_API_KEY";
        }
        if (name.contains("codex") || command.contains("codex") || command.contains("openai")) {
            return "OPENAI_API_KEY";
        }
        if (name.contains("qwen") || command.contains("qwen") || command.contains("dashscope")) {
            return "DASHSCOPE_API_KEY";
        }
        if (name.contains("gemini") || command.contains("gemini") || command.contains("google-genai")) {
            return "GOOGLE_API_KEY";
        }
        // opencode multi-model — no single canonical env var.
        return null;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
