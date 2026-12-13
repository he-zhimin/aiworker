package com.aiworker.skill.runtime;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import com.aiworker.skill.manifest.SkillManifest;
import com.aiworker.skill.runtime.SkillFrontmatterParser.SkillDependencies;
import com.aiworker.tool.ToolRegistry;
import com.aiworker.tool.model.ToolEntity;
import com.aiworker.tool.repository.ToolMapper;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 技能依赖检查器
 * 检查 commands / env / tools / platforms / endpoints 依赖是否满足
 */
@Slf4j
@Service
public class SkillDependencyChecker {

    private final ToolMapper toolMapper;
    private final ToolRegistry toolRegistry;

    /**
     * {@code @Lazy} on {@link ToolRegistry}: this bean is constructed during startup,
     * and ToolRegistry transitively depends on MCP / plugin infrastructure that also
     * runs early — the lazy proxy breaks that cycle.
     */
    public SkillDependencyChecker(ToolMapper toolMapper, @Lazy ToolRegistry toolRegistry) {
        this.toolMapper = toolMapper;
        this.toolRegistry = toolRegistry;
    }

    private static final String CURRENT_OS = detectOS();

    /**
     * 60s in-memory cache for command-availability probes (RFC-090 §14.7).
     * Each {@code refreshActiveSkills()} pass calls
     * {@link #isCommandAvailable(String)} once per declared binary; without
     * caching that triples ProcessBuilder calls when many skills share the
     * same prereq (e.g. python3 / ffmpeg).
     */
    private final Cache<String, Boolean> commandAvailability = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60))
            .maximumSize(256)
            .build();

    /** Timeout for a single endpoint reachability probe (TCP connect). */
    private static final int ENDPOINT_PROBE_TIMEOUT_MS = 1500;

    /**
     * 60s cache for endpoint reachability probes, keyed by {@code host:port}.
     * Same rhythm as {@link #commandAvailability}: every active-skills
     * refresh re-evaluates each feature requirement, and without caching,
     * N skills declaring the same service address would each open a socket
     * (blocking up to the probe timeout) per pass. Network state is also
     * the most volatile requirement class, so a short TTL keeps the
     * "service unreachable" verdict from going stale after a VPN connect.
     */
    private final Cache<String, Boolean> endpointReachability = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60))
            .maximumSize(256)
            .build();

    /**
     * 检查依赖
     */
    public DependencyCheckResult check(SkillDependencies dependencies, List<String> platforms, String skillName) {
        List<String> missing = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        boolean allSatisfied = true;

        // 1. 平台检查
        if (platforms != null && !platforms.isEmpty()) {
            boolean platformMatch = platforms.stream()
                .anyMatch(p -> p.equalsIgnoreCase(CURRENT_OS));
            if (!platformMatch) {
                missing.add("platform:" + CURRENT_OS + " (requires: " + String.join(", ", platforms) + ")");
                allSatisfied = false;
            }
        }

        if (dependencies == null || dependencies.isEmpty()) {
            return DependencyCheckResult.builder()
                .skillName(skillName)
                .satisfied(allSatisfied)
                .missing(missing)
                .warnings(warnings)
                .summary(allSatisfied ? "All dependencies satisfied" : buildSummary(missing))
                .build();
        }

        // 2. 命令检查
        for (String cmd : dependencies.getCommands()) {
            if (!isCommandAvailable(cmd)) {
                missing.add("command:" + cmd);
                allSatisfied = false;
            }
        }

        // 3. 环境变量检查
        for (String envVar : dependencies.getEnv()) {
            String value = System.getenv(envVar);
            if (value == null || value.isBlank()) {
                missing.add("env:" + envVar);
                allSatisfied = false;
            }
        }

        // 4. 内部工具检查 — fetch the runtime function-name set once per skill
        //    so we don't hit reflection N times when a skill lists many tools.
        Set<String> runtimeFunctionNames = dependencies.getTools().isEmpty()
                ? Set.of()
                : fetchRuntimeFunctionNames();
        for (String toolName : dependencies.getTools()) {
            if (!isToolAvailable(toolName, runtimeFunctionNames)) {
                missing.add("tool:" + toolName);
                allSatisfied = false;
            }
        }

        return DependencyCheckResult.builder()
            .skillName(skillName)
            .satisfied(allSatisfied)
            .missing(missing)
            .warnings(warnings)
            .summary(allSatisfied ? "All dependencies satisfied" : buildSummary(missing))
            .build();
    }

    // ==================== 检查方法 ====================

    private boolean isCommandAvailable(String command) {
        Boolean cached = commandAvailability.getIfPresent(command);
        if (cached != null) return cached;
        boolean available = probeCommand(command);
        commandAvailability.put(command, available);
        return available;
    }

    private boolean probeCommand(String command) {
        if (command == null || command.isBlank()) return false;
        String cmd = command.trim();
        // Primary probe: resolve the executable against the JVM's own PATH.
        // This is both faster and far more reliable than shelling out to
        // `where` — the external probe silently reported "missing" for every
        // binary (python / python3 / node) once the process environment and
        // the `where` child process disagreed about PATH, which gated
        // deck-studio out of the active skill set and broke load_skill /
        // read_skill_file with "not found or not enabled".
        if (isCommandOnPath(cmd)) return true;
        // Fallback: the external lookup still catches binaries that are
        // reachable through PATHEXT / shell aliases the in-process scan
        // cannot see.
        try {
            String checkCmd = isWindows() ? "where" : "which";
            ProcessBuilder pb = new ProcessBuilder(checkCmd, cmd);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            // Drain the child's stdout on a separate daemon thread: reading it
            // inline would block forever whenever the child hangs, and the
            // process would then never reach waitFor() below.
            Thread drain = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream()))) {
                    while (reader.readLine() != null) { /* drain */ }
                } catch (Exception ignored) {
                    // stream closed with the process
                }
            }, "cmd-probe-drain:" + cmd);
            drain.setDaemon(true);
            drain.start();

            boolean finished = process.waitFor(COMMAND_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                log.warn("[SkillDep] command probe timed out after {}s: '{}'", COMMAND_PROBE_TIMEOUT_SECONDS, cmd);
                return false;
            }
            int exit = process.exitValue();
            if (exit != 0) {
                log.warn("[SkillDep] command probe '{}' returned exit={} (not found on PATH)", cmd, exit);
            }
            return exit == 0;
        } catch (Exception e) {
            log.warn("[SkillDep] command probe failed for '{}': {}", cmd, e.getMessage());
            return false;
        }
    }

    /** Timeout for a single external command probe. */
    private static final int COMMAND_PROBE_TIMEOUT_SECONDS = 10;

    /**
     * Resolve {@code command} against the JVM's PATH without spawning a
     * child process.
     *
     * <p>Mirrors what {@code where} / {@code which} do: scan every PATH
     * entry for an executable file with the command's name, honouring
     * PATHEXT on Windows. The current directory is checked first, matching
     * the platform's own command resolution order.</p>
     *
     * <p>A candidate counts as present when it exists and is a regular file.
     * Executability is not tested here — on Windows the extension list
     * already decides that, and on POSIX the file mode is the authority but
     * a probe that actually execs the binary would be far too expensive to
     * run for every skill dependency.</p>
     */
    private boolean isCommandOnPath(String command) {
        if (command.indexOf('/') >= 0 || command.indexOf('\\') >= 0) {
            // An explicit path: check it directly.
            File f = new File(command);
            return f.isFile();
        }
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) return false;
        String[] extensions = commandExtensions();
        File cwd = new File(System.getProperty("user.dir", "."));
        if (matchesExecutable(cwd, command, extensions)) return true;
        for (String entry : path.split(File.pathSeparator)) {
            if (entry == null || entry.isBlank()) continue;
            File dir = new File(entry.trim());
            if (matchesExecutable(dir, command, extensions)) return true;
        }
        return false;
    }

    /** True when {@code dir} holds an executable file named {@code command}. */
    private boolean matchesExecutable(File dir, String command, String[] extensions) {
        if (dir == null) return false;
        for (String ext : extensions) {
            File candidate = new File(dir, command + ext);
            if (candidate.isFile()) return true;
        }
        // A file with no extension is executable on POSIX; on Windows it is
        // not, but checking it costs nothing and helps cross-platform setups.
        return extensions.length > 0 && new File(dir, command).isFile();
    }

    /** Extensions to try for an extension-less command name. */
    private String[] commandExtensions() {
        if (!isWindows()) return new String[]{""};
        String pathExt = System.getenv("PATHEXT");
        if (pathExt == null || pathExt.isBlank()) {
            return new String[]{".COM", ".EXE", ".BAT", ".CMD"};
        }
        String[] parts = pathExt.split(";");
        List<String> exts = new ArrayList<>();
        for (String p : parts) {
            if (p == null || p.isBlank()) continue;
            exts.add(p.trim().toLowerCase(Locale.ROOT));
        }
        if (exts.isEmpty()) return new String[]{".COM", ".EXE", ".BAT", ".CMD"};
        return exts.toArray(new String[0]);
    }

    /**
     * The runtime registry (ToolRegistry) is authoritative: it knows the exact
     * function names LLMs and skills call by ({@code @Tool} method name / MCP
     * tool id / plugin tool name). The {@code aiworker_tool} DB overlay stores
     * class names + bean names and does NOT match that vocabulary, so checking
     * the DB alone mis-reports every real skill dependency as "missing".
     *
     * <p>We keep the DB lookup as a secondary fallback for the edge case where
     * someone has inserted a custom row whose {@code name} happens to equal the
     * function name.
     */
    private boolean isToolAvailable(String toolName, Set<String> runtimeFunctionNames) {
        if (runtimeFunctionNames.contains(toolName)) {
            return true;
        }
        try {
            Long count = toolMapper.selectCount(new LambdaQueryWrapper<ToolEntity>()
                .eq(ToolEntity::getName, toolName)
                .eq(ToolEntity::getEnabled, true));
            return count > 0;
        } catch (Exception e) {
            log.debug("Tool check failed for '{}': {}", toolName, e.getMessage());
            return false;
        }
    }

    private Set<String> fetchRuntimeFunctionNames() {
        try {
            return toolRegistry.availableFunctionNames();
        } catch (Exception e) {
            log.warn("Failed to fetch runtime tool function names, falling back to DB check only: {}",
                    e.getMessage());
            return Set.of();
        }
    }

    // ==================== Endpoint reachability ====================

    /** Parsed {@code host:port} target of an endpoint requirement. */
    record EndpointTarget(String host, int port) {}

    /**
     * Parse an endpoint requirement's check target into {@code host:port}.
     * Accepted forms:
     * <ul>
     *   <li>{@code http(s)://host[:port][/path]} — port defaults to the
     *       scheme's standard port when omitted</li>
     *   <li>{@code host:port}</li>
     *   <li>{@code host} — port defaults to 80</li>
     * </ul>
     * Returns {@code null} when the target is blank or unparseable, which
     * the caller maps to {@code UNKNOWN} — a misdeclared manifest must not
     * flip a skill to setup-needed.
     */
    static EndpointTarget parseEndpointTarget(String target) {
        if (target == null || target.isBlank()) return null;
        String t = target.strip();
        try {
            if (t.contains("://")) {
                URI uri = URI.create(t);
                String host = uri.getHost();
                if (host == null || host.isBlank()) return null;
                int port = uri.getPort();
                if (port <= 0) {
                    port = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
                }
                return new EndpointTarget(host, port);
            }
            int colon = t.lastIndexOf(':');
            if (colon > 0 && colon < t.length() - 1) {
                String maybePort = t.substring(colon + 1);
                if (!maybePort.isEmpty() && maybePort.chars().allMatch(Character::isDigit)) {
                    return new EndpointTarget(t.substring(0, colon), Integer.parseInt(maybePort));
                }
            }
            if (t.contains("/") || t.contains(":")) return null;
            return new EndpointTarget(t, 80);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isEndpointReachable(EndpointTarget target) {
        String key = target.host() + ":" + target.port();
        Boolean cached = endpointReachability.getIfPresent(key);
        if (cached != null) return cached;
        boolean reachable = probeEndpoint(target);
        endpointReachability.put(key, reachable);
        return reachable;
    }

    private boolean probeEndpoint(EndpointTarget target) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.host(), target.port()), ENDPOINT_PROBE_TIMEOUT_MS);
            return true;
        } catch (Exception e) {
            log.debug("Endpoint probe failed for {}:{} — {}", target.host(), target.port(), e.getMessage());
            return false;
        }
    }

    private static boolean isWindows() {
        return CURRENT_OS.equals("windows");
    }

    private static String detectOS() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "macos";
        if (os.contains("win")) return "windows";
        if (os.contains("linux")) return "linux";
        return os;
    }

    private String buildSummary(List<String> missing) {
        if (missing.isEmpty()) return "All dependencies satisfied";
        return "Missing: " + String.join(", ", missing);
    }

    // ==================== RFC-090 Phase 2 — per-feature checks (§14.1 / §14.7) ====================

    /**
     * RFC-090 §14.7 — typed requirement classes.
     *
     * <p>Drives {@link #checkRequirement} so callers can ask for a specific
     * probe regardless of how the manifest expressed it. {@code ANY} is the
     * fallback when the manifest doesn't declare a type — we infer.
     */
    public enum RequirementType { BINARY, ENV_VAR, API_KEY, ENDPOINT, ANY }

    /**
     * Status for a single requirement after probing.
     */
    public enum RequirementStatus { SATISFIED, MISSING, UNKNOWN }

    /**
     * Per-feature evaluation result (RFC-090 §14.1).
     *
     * <p>Used by {@code SkillPackageResolver} to populate
     * {@code featureStatuses} on {@code ResolvedSkill}.
     */
    @Data
    @Builder
    public static class FeatureCheckResult {
        private String featureId;
        /** READY | SETUP_NEEDED | UNSUPPORTED — mirrors ResolvedSkill.FeatureStatus. */
        private String status;
        @Builder.Default
        private List<String> missing = new ArrayList<>();
        private String reason;
    }

    /**
     * Probe one manifest requirement.
     *
     * <p>{@code env_var} / {@code api_key} are equivalent for the purposes
     * of this check — both go through {@link System#getenv(String)} on
     * the {@code check} target.
     */
    public RequirementStatus checkRequirement(SkillManifest.RequirementDef req) {
        if (req == null || req.getKey() == null) return RequirementStatus.UNKNOWN;
        RequirementType type = inferType(req);
        String target = req.getCheck() == null || req.getCheck().isBlank() ? req.getKey() : req.getCheck();
        try {
            return switch (type) {
                case BINARY -> isCommandAvailable(target) ? RequirementStatus.SATISFIED : RequirementStatus.MISSING;
                case ENV_VAR, API_KEY -> {
                    String value = System.getenv(target);
                    yield (value != null && !value.isBlank()) ? RequirementStatus.SATISFIED : RequirementStatus.MISSING;
                }
                case ENDPOINT -> {
                    // Reachability, not liveness: a TCP connect proves the
                    // current deployment can route to the service (intranet
                    // address + wrong network segment is the classic failure),
                    // without depending on the service answering a particular
                    // HTTP verb on its base path.
                    EndpointTarget ep = parseEndpointTarget(target);
                    if (ep == null) yield RequirementStatus.UNKNOWN;
                    yield isEndpointReachable(ep) ? RequirementStatus.SATISFIED : RequirementStatus.MISSING;
                }
                case ANY -> RequirementStatus.UNKNOWN;
            };
        } catch (Exception e) {
            log.debug("Requirement check failed for '{}': {}", req.getKey(), e.getMessage());
            return RequirementStatus.UNKNOWN;
        }
    }

    private RequirementType inferType(SkillManifest.RequirementDef req) {
        String declared = req.getType();
        if (declared != null) {
            return switch (declared.toLowerCase(Locale.ROOT)) {
                case "binary" -> RequirementType.BINARY;
                case "env_var", "env" -> RequirementType.ENV_VAR;
                case "api_key", "key" -> RequirementType.API_KEY;
                case "endpoint", "url", "service" -> RequirementType.ENDPOINT;
                default -> RequirementType.ANY;
            };
        }
        // Fall back to a key-prefix heuristic so legacy manifests work:
        // synthesized "cmd:..." / "env:..." keys get the right type.
        if (req.getKey() != null) {
            String k = req.getKey().toLowerCase(Locale.ROOT);
            if (k.startsWith("cmd:") || k.startsWith("bin:")) return RequirementType.BINARY;
            if (k.startsWith("env:")) return RequirementType.ENV_VAR;
            if (k.endsWith("_api_key") || k.endsWith("_key")) return RequirementType.API_KEY;
        }
        // A check target that looks like a URL is an endpoint probe even
        // without a declared type.
        if (req.getCheck() != null && req.getCheck().contains("://")) {
            return RequirementType.ENDPOINT;
        }
        return RequirementType.ANY;
    }

    /**
     * Evaluate a single feature against a manifest's requirement table.
     *
     * <p>Status semantics:
     * <ul>
     *   <li>{@code UNSUPPORTED} — current OS not in {@code feature.platforms}</li>
     *   <li>{@code SETUP_NEEDED} — at least one referenced requirement is missing</li>
     *   <li>{@code READY} — all referenced requirements satisfied (or unknown)</li>
     * </ul>
     * Empty {@code requires}/{@code platforms} on a feature means
     * "no constraint" — the feature is always READY for that axis.
     */
    public FeatureCheckResult checkFeature(SkillManifest.FeatureDef feature,
                                           Map<String, SkillManifest.RequirementDef> requirementsByKey) {
        FeatureCheckResult.FeatureCheckResultBuilder b = FeatureCheckResult.builder()
                .featureId(feature == null ? null : feature.getId());
        if (feature == null) {
            return b.status("READY").build();
        }

        // 1. Platform gate
        List<String> platforms = feature.getPlatforms();
        if (platforms != null && !platforms.isEmpty()) {
            boolean platformMatch = platforms.stream().anyMatch(p -> p.equalsIgnoreCase(CURRENT_OS));
            if (!platformMatch) {
                String reason = feature.getUnsupportedMessage() != null && !feature.getUnsupportedMessage().isBlank()
                        ? feature.getUnsupportedMessage()
                        : "Unsupported on " + CURRENT_OS;
                return b.status("UNSUPPORTED").reason(reason).build();
            }
        }

        // 2. Requirement gate
        List<String> missing = new ArrayList<>();
        if (feature.getRequires() != null && !feature.getRequires().isEmpty()
                && requirementsByKey != null) {
            for (String key : feature.getRequires()) {
                SkillManifest.RequirementDef req = requirementsByKey.get(key);
                if (req == null) {
                    missing.add(key + " (undeclared)");
                    continue;
                }
                RequirementStatus st = checkRequirement(req);
                if (st == RequirementStatus.MISSING) missing.add(key);
            }
        }
        if (!missing.isEmpty()) {
            return b.status("SETUP_NEEDED").missing(missing)
                    .reason(feature.getFallbackMessage())
                    .build();
        }
        return b.status("READY").build();
    }

    // ==================== 结果模型 ====================

    @Data
    @Builder
    public static class DependencyCheckResult {
        private String skillName;
        private boolean satisfied;
        @Builder.Default
        private List<String> missing = new ArrayList<>();
        @Builder.Default
        private List<String> warnings = new ArrayList<>();
        private String summary;
    }
}
