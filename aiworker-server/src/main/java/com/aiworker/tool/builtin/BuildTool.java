package com.aiworker.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.aiworker.config.AicodingProperties;

/**
 * Build check tool — runs Maven compile in the SRM repository to verify
 * that code changes compile successfully.
 * <p>
 * Uses the configured JDK 8 + Maven from {@code ai-coding.srm} properties.
 * Runs in offline mode ({@code -o}) to avoid network dependencies.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BuildTool {

    private final ObjectMapper objectMapper;
    private final AicodingProperties props;

    private File repoDir() {
        return new File(props.getSrm().getRepoDir());
    }

    private String mvnHome() {
        return props.getSrm().getMvn().getHome();
    }

    private String jdk8Home() {
        return props.getSrm().getMvn().getJdk8Home();
    }

    @Tool(name = "build_check", description = """
        Run Maven compile to verify code changes compile successfully.
        Actions:
        - compile: run 'mvn -o compile -pl <module>' in the SRM repo
        - test: run 'mvn -o test -pl <module>' (optional, for modules with tests)
        """)
    public JsonNode execute(
            @ToolParam(description = "Action: compile | test") String action,
            @ToolParam(description = "Maven module path (e.g. sdk-project-supplier-impl)") String module,
            @ToolParam(description = "Additional Maven options") String options
    ) throws IOException, InterruptedException {
        log.info("[build_check] action={}, module={}", action, module);

        if (module == null || module.isBlank()) {
            return errorResult("module required (e.g. sdk-project-supplier-impl)");
        }

        List<String> cmd = new ArrayList<>();
        String mvnCmd = new File(mvnHome(), "bin/mvn.cmd").getAbsolutePath();
        cmd.add(mvnCmd);
        cmd.add("-o"); // offline
        cmd.add(action.equals("test") ? "test" : "compile");
        cmd.add("-pl");
        cmd.add(module);
        if (options != null && !options.isBlank()) {
            for (String opt : options.split("\\s+")) {
                cmd.add(opt);
            }
        }

        log.info("[build_check] executing: {}", String.join(" ", cmd));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(repoDir());
        Map<String, String> env = pb.environment();
        env.put("JAVA_HOME", jdk8Home());
        env.put("PATH", jdk8Home() + "\\bin;" + env.getOrDefault("PATH", ""));
        pb.redirectErrorStream(true);

        Process proc = pb.start();
        String stdout = new String(proc.getInputStream().readAllBytes());
        boolean finished = proc.waitFor(10, TimeUnit.MINUTES);
        if (!finished) {
            proc.destroyForcibly();
            return resultMap("action", action, "module", module, "success", false,
                    "error", "Build timed out after 10 minutes", "output", stdout.substring(0, Math.min(stdout.length(), 5000)));
        }

        boolean success = proc.exitValue() == 0;
        String tail = stdout.length() > 3000 ? stdout.substring(stdout.length() - 3000) : stdout;

        if (!success) {
            // Extract first few error lines
            String[] lines = stdout.split("\\r?\\n");
            StringBuilder errors = new StringBuilder();
            for (String line : lines) {
                if (line.contains("[ERROR]") || line.contains("ERROR")) {
                    errors.append(line).append("\n");
                    if (errors.length() > 2000) break;
                }
            }
            return resultMap("action", action, "module", module, "success", false,
                    "exitCode", proc.exitValue(), "errors", errors.toString(), "outputTail", tail);
        }

        return resultMap("action", action, "module", module, "success", true,
                "exitCode", 0, "outputTail", tail);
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
}