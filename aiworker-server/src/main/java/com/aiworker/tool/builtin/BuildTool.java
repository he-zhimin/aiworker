package com.aiworker.tool.builtin;

import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.exception.aiworkerException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Build check tool — runs the resolved code project's build/test command.
 * <p>
 * The project comes from the executing agent's business domain (see
 * {@link CodeProjectService#resolveForAgent}), so repository path, build
 * system, toolchain homes and timeout are per-project configuration rather
 * than machine-global properties. No shell is involved: commands are arrays
 * built from the project profile or an explicit {@code build_command} /
 * {@code test_command} template with {@code {repo}} / {@code {module}} /
 * {@code {action}} / {@code {options}} placeholders.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuildTool {

    private static final int DEFAULT_TIMEOUT_SECS = 600;
    private static final boolean WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("win");

    private final ObjectMapper objectMapper;
    private final CodeProjectService codeProjectService;

    @Tool(name = "build_check", description = """
        Run the code project's build to verify code changes compile.
        Actions:
        - compile: run the project's build command
        - test: run the project's test command
        The project is resolved from the agent's business domain (its default project);
        pass project=<slug> to pick another project of the same domain. Build system,
        toolchain homes, environment and timeout come from the project profile.
        """)
    public JsonNode execute(
            @ToolParam(description = "Action: compile | test") String action,
            @ToolParam(description = "Module path for multi-module builds (optional)") String module,
            @ToolParam(description = "Extra command-line options (optional)") String options,
            @ToolParam(description = "Code project slug (optional; defaults to the domain default)") String projectSlug,
            @Nullable ToolContext ctx
    ) {
        String act = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (!act.equals("compile") && !act.equals("test")) {
            return errorResult("Unknown action: " + action + ". Valid: compile,test");
        }
        log.info("[build_check] action={}, module={}, project={}", act, module, projectSlug);

        CodeProjectEntity project;
        File repoDir;
        List<String> cmd;
        Map<String, String> extraEnv;
        try {
            project = codeProjectService.resolveForAgent(agentId(ctx), projectSlug);
            repoDir = requireRepoDir(project);
            cmd = buildCommand(project, act, module, options);
            extraEnv = parseEnvJson(project);
        } catch (aiworkerException e) {
            return errorResult(e.getMessage());
        }

        int timeout = project.getTimeoutSecs() != null && project.getTimeoutSecs() > 0
                ? project.getTimeoutSecs() : DEFAULT_TIMEOUT_SECS;
        log.info("[build_check] executing in {} (timeout {}s): {}", repoDir, timeout, cmd);

        File logFile;
        try {
            logFile = File.createTempFile("aiworker-build-", ".log");
        } catch (IOException e) {
            return errorResult("无法创建构建日志文件：" + e.getMessage());
        }

        Process proc;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repoDir);
            Map<String, String> env = pb.environment();
            applyToolchainEnv(env, project);
            env.putAll(extraEnv);
            pb.redirectErrorStream(true);
            pb.redirectOutput(logFile);
            proc = pb.start();
        } catch (IOException e) {
            deleteQuietly(logFile);
            return errorResult("无法启动构建命令 " + cmd.get(0) + "：" + e.getMessage());
        }

        boolean finished;
        try {
            finished = proc.waitFor(timeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
            String partial = tail(readLog(logFile), 5000);
            deleteQuietly(logFile);
            return errorResult("构建被中断" + (partial.isEmpty() ? "" : "，输出：" + partial));
        }
        if (!finished) {
            proc.destroyForcibly();
            String partial = tail(readLog(logFile), 5000);
            deleteQuietly(logFile);
            return resultMap("project", project.getSlug(), "action", act, "success", false,
                    "error", "构建超时（" + timeout + "s，来自项目配置 timeout_secs）", "output", partial);
        }

        int exit = proc.exitValue();
        String output = readLog(logFile);
        deleteQuietly(logFile);
        if (exit != 0) {
            return resultMap("project", project.getSlug(), "action", act, "success", false,
                    "exitCode", exit, "errors", extractErrors(output), "outputTail", tail(output, 3000));
        }
        return resultMap("project", project.getSlug(), "action", act, "success", true,
                "exitCode", 0, "outputTail", tail(output, 3000));
    }

    // ==================== 项目解析 ====================

    private static Long agentId(ToolContext ctx) {
        return ctx == null ? null : ChatOrigin.from(ctx).agentId();
    }

    private File requireRepoDir(CodeProjectEntity project) {
        String path = project.getLocalPath();
        if (path == null || path.isBlank()) {
            throw new aiworkerException("代码项目「" + project.getName() + "」(slug=" + project.getSlug()
                    + ") 未配置 local_path（本地仓库目录）");
        }
        File dir = new File(path);
        if (!dir.isDirectory()) {
            throw new aiworkerException("代码项目「" + project.getName() + "」的 local_path 不存在或不是目录："
                    + path);
        }
        return dir;
    }

    private Map<String, String> parseEnvJson(CodeProjectEntity project) {
        String json = project.getEnvJson();
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node == null || !node.isObject()) {
                throw new aiworkerException("代码项目「" + project.getName() + "」的 env_json 必须是 JSON 对象");
            }
            Map<String, String> env = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> env.put(e.getKey(), e.getValue().asText()));
            return env;
        } catch (JsonProcessingException e) {
            throw new aiworkerException("代码项目「" + project.getName() + "」的 env_json 不是合法 JSON："
                    + e.getOriginalMessage());
        }
    }

    // ==================== 命令构建 ====================

    private List<String> buildCommand(CodeProjectEntity project, String action, String module, String options) {
        boolean test = "test".equals(action);
        String template = test ? project.getTestCommand() : project.getBuildCommand();
        if (template != null && !template.isBlank()) {
            return expandTemplate(template, project, action, module, options);
        }
        return defaultCommand(project, action, module, options);
    }

    private List<String> defaultCommand(CodeProjectEntity project, String action, String module, String options) {
        boolean test = "test".equals(action);
        String system = project.getBuildSystem() == null ? "none"
                : project.getBuildSystem().trim().toLowerCase(Locale.ROOT);
        List<String> cmd = new ArrayList<>();
        switch (system) {
            case "maven" -> {
                cmd.add(mavenExecutable(project));
                cmd.add(test ? "test" : "compile");
                if (!isBlank(module)) {
                    cmd.add("-pl");
                    cmd.add(module);
                }
            }
            case "gradle" -> {
                String task = test ? "test" : "compileJava";
                cmd.add(gradleExecutable(project));
                cmd.add(isBlank(module) ? task : module + ":" + task);
            }
            case "npm" -> {
                cmd.add(nodeExecutable(project, "npm"));
                if (test) {
                    cmd.add("test");
                } else {
                    cmd.add("run");
                    cmd.add("build");
                }
            }
            case "pnpm" -> {
                cmd.add(nodeExecutable(project, "pnpm"));
                cmd.add(test ? "test" : "build");
            }
            case "yarn" -> {
                cmd.add(nodeExecutable(project, "yarn"));
                cmd.add(test ? "test" : "build");
            }
            case "dotnet" -> {
                cmd.add(dotnetExecutable(project));
                cmd.add(test ? "test" : "build");
                if (!isBlank(module)) {
                    cmd.add(module);
                }
            }
            case "custom" -> throw new aiworkerException("代码项目「" + project.getName()
                    + "」build_system=custom，但未配置 " + (test ? "test_command" : "build_command")
                    + "；请在代码项目档案中填写命令模板");
            case "none", "" -> throw new aiworkerException("代码项目「" + project.getName()
                    + "」未配置构建方式：请设置 build_system（maven/gradle/npm/pnpm/yarn/dotnet/custom）"
                    + "或直接填写 " + (test ? "test_command" : "build_command"));
            default -> throw new aiworkerException("不支持的 build_system：" + system
                    + "（支持 maven/gradle/npm/pnpm/yarn/dotnet/custom/none）");
        }
        appendOptions(cmd, options);
        return cmd;
    }

    private List<String> expandTemplate(String template, CodeProjectEntity project, String action,
                                        String module, String options) {
        List<String> out = new ArrayList<>();
        for (String token : tokenize(template)) {
            if ("{module}".equals(token)) {
                if (!isBlank(module)) {
                    out.add(module);
                }
                continue;
            }
            if ("{options}".equals(token)) {
                appendOptions(out, options);
                continue;
            }
            out.add(token.replace("{repo}", project.getLocalPath()).replace("{action}", action));
        }
        if (out.isEmpty()) {
            throw new aiworkerException("代码项目「" + project.getName() + "」的命令模板展开后为空");
        }
        return out;
    }

    /** 轻量分词：支持单/双引号，仅用于配置里的命令模板，不经过 shell。 */
    static List<String> tokenize(String template) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (Character.isWhitespace(c) && !inSingle && !inDouble) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    private void appendOptions(List<String> cmd, String options) {
        if (options == null || options.isBlank()) {
            return;
        }
        for (String opt : options.trim().split("\\s+")) {
            cmd.add(opt);
        }
    }

    // ==================== 可执行文件与工具链 ====================

    private String mavenExecutable(CodeProjectEntity project) {
        File wrapper = new File(project.getLocalPath(), WINDOWS ? "mvnw.cmd" : "mvnw");
        if (wrapper.isFile()) {
            return wrapper.getAbsolutePath();
        }
        return toolExecutable(project, project.getToolchainHome(), "mvn");
    }

    private String gradleExecutable(CodeProjectEntity project) {
        File wrapper = new File(project.getLocalPath(), WINDOWS ? "gradlew.bat" : "gradlew");
        if (wrapper.isFile()) {
            return wrapper.getAbsolutePath();
        }
        return toolExecutable(project, project.getToolchainHome(), "gradle");
    }

    private String nodeExecutable(CodeProjectEntity project, String name) {
        return toolExecutable(project, project.getNodeHome(), name);
    }

    private String dotnetExecutable(CodeProjectEntity project) {
        return toolExecutable(project, project.getToolchainHome(), "dotnet");
    }

    /**
     * toolchain_home 可选；配置后必须在 &lt;home&gt;/bin 或 home 下找到可执行文件
     * （Node.js 在 Windows 上直接放在安装根目录）。未配置时用裸名走 PATH。
     */
    private String toolExecutable(CodeProjectEntity project, String home, String name) {
        if (home == null || home.isBlank()) {
            return name;
        }
        String exe = WINDOWS ? name + ".cmd" : name;
        List<String> candidates = List.of(
                new File(new File(home, "bin"), exe).getPath(),
                new File(new File(home, "bin"), name).getPath(),
                new File(home, exe).getPath(),
                new File(home, name).getPath());
        for (String candidate : candidates) {
            if (new File(candidate).isFile()) {
                return candidate;
            }
        }
        throw new aiworkerException("代码项目「" + project.getName() + "」配置的工具目录下找不到可执行文件 "
                + name + "（已在 " + home + " 及其 bin/ 下查找）");
    }

    private void applyToolchainEnv(Map<String, String> env, CodeProjectEntity project) {
        List<String> dirs = new ArrayList<>();
        if (!isBlank(project.getJavaHome())) {
            env.put("JAVA_HOME", project.getJavaHome());
            dirs.add(new File(project.getJavaHome(), "bin").getPath());
        }
        if (!isBlank(project.getNodeHome())) {
            dirs.add(project.getNodeHome());
            dirs.add(new File(project.getNodeHome(), "bin").getPath());
        }
        if (!isBlank(project.getToolchainHome())) {
            dirs.add(new File(project.getToolchainHome(), "bin").getPath());
            dirs.add(project.getToolchainHome());
        }
        if (!dirs.isEmpty()) {
            env.put("PATH", String.join(File.pathSeparator, dirs) + File.pathSeparator
                    + env.getOrDefault("PATH", ""));
        }
    }

    // ==================== 结果 ====================

    private String readLog(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()));
        } catch (IOException e) {
            return "";
        }
    }

    private void deleteQuietly(File file) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private String extractErrors(String output) {
        StringBuilder errors = new StringBuilder();
        for (String line : output.split("\\r?\\n")) {
            if (line.contains("ERROR") || line.contains("error")) {
                errors.append(line).append("\n");
                if (errors.length() > 2000) {
                    break;
                }
            }
        }
        return errors.toString();
    }

    private String tail(String output, int maxChars) {
        return output.length() > maxChars ? output.substring(output.length() - maxChars) : output;
    }

    private JsonNode resultMap(Object... kv) {
        ObjectNode node = objectMapper.createObjectNode();
        for (int i = 0; i < kv.length; i += 2) {
            String key = (String) kv[i];
            Object val = kv[i + 1];
            if (val instanceof String) node.put(key, (String) val);
            else if (val instanceof Integer) node.put(key, (Integer) val);
            else if (val instanceof Boolean) node.put(key, (Boolean) val);
            else if (val instanceof Long) node.put(key, (Long) val);
            else node.putPOJO(key, val);
        }
        return node;
    }

    private JsonNode errorResult(String msg) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("success", false);
        node.put("error", msg);
        return node;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
