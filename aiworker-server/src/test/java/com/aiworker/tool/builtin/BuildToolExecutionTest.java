package com.aiworker.tool.builtin;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end guard for the generic build runner: a fake project on disk with a
 * custom command must build without Maven, JDK 8 or any machine-global config.
 */
class BuildToolExecutionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private BuildTool toolFor(CodeProjectEntity project) {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project);
        return new BuildTool(objectMapper, service);
    }

    private CodeProjectEntity project(Path repo, String buildCommand) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setName("fake");
        project.setSlug("fake");
        project.setLocalPath(repo.toString());
        project.setBuildSystem("custom");
        project.setBuildCommand(buildCommand);
        project.setTimeoutSecs(120);
        return project;
    }

    @Test
    @DisplayName("custom command template builds a fake project (no Maven / JDK 8)")
    void customCommandRuns(@TempDir Path tmp) {
        // Quoted executable path exercises the tokenizer too (java.home may
        // contain spaces on Windows).
        BuildTool tool = toolFor(project(tmp, "\"" + javaExecutable() + "\" -version"));

        JsonNode res = tool.execute("compile", null, null, null, null);

        assertThat(res.path("success").asBoolean()).isTrue();
        assertThat(res.path("exitCode").asInt()).isZero();
        assertThat(res.path("project").asText()).isEqualTo("fake");
    }

    @Test
    @DisplayName("non-zero exit surfaces exitCode and error lines")
    void failingCommandReportsExitCode(@TempDir Path tmp) {
        BuildTool tool = toolFor(project(tmp,
                "\"" + javaExecutable() + "\" -XX:+NoSuchFlagAiworkerTest"));

        JsonNode res = tool.execute("compile", null, null, null, null);

        assertThat(res.path("success").asBoolean()).isFalse();
        assertThat(res.path("exitCode").asInt()).isNotZero();
    }

    @Test
    @DisplayName("missing executable is reported, not thrown")
    void missingExecutableIsReported(@TempDir Path tmp) {
        BuildTool tool = toolFor(project(tmp, "aiworker-no-such-binary-12345"));

        JsonNode res = tool.execute("compile", null, null, null, null);

        assertThat(res.path("success").asBoolean()).isFalse();
        assertThat(res.path("error").asText()).contains("无法启动构建命令");
    }

    @Test
    @DisplayName("gradle wrapper project builds without Maven on PATH")
    void gradleWrapperProjectBuilds(@TempDir Path tmp) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path wrapper = tmp.resolve(windows ? "gradlew.bat" : "gradlew");
        String script = windows ? "@echo off\r\nexit /b 0\r\n" : "#!/bin/sh\nexit 0\n";
        Files.writeString(wrapper, script);
        wrapper.toFile().setExecutable(true);

        CodeProjectEntity gradle = new CodeProjectEntity();
        gradle.setName("fake-gradle");
        gradle.setSlug("fake-gradle");
        gradle.setLocalPath(tmp.toString());
        gradle.setBuildSystem("gradle");
        gradle.setTimeoutSecs(120);

        JsonNode res = toolFor(gradle).execute("compile", null, null, null, null);

        assertThat(res.path("success").asBoolean()).isTrue();
        assertThat(res.path("exitCode").asInt()).isZero();
        assertThat(res.path("project").asText()).isEqualTo("fake-gradle");
    }

    @Test
    @DisplayName("dotnet build system runs dotnet build from toolchain_home")
    void dotnetProjectBuilds(@TempDir Path tmp) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path dotnet = tmp.resolve(windows ? "dotnet.cmd" : "dotnet");
        String script = windows ? "@echo off\r\nexit /b 0\r\n" : "#!/bin/sh\nexit 0\n";
        Files.writeString(dotnet, script);
        dotnet.toFile().setExecutable(true);

        CodeProjectEntity project = new CodeProjectEntity();
        project.setName("fake-dotnet");
        project.setSlug("fake-dotnet");
        project.setLocalPath(tmp.toString());
        project.setBuildSystem("dotnet");
        project.setToolchainHome(tmp.toString());
        project.setTimeoutSecs(120);

        JsonNode res = toolFor(project).execute("compile", null, null, null, null);

        assertThat(res.path("success").asBoolean()).isTrue();
        assertThat(res.path("exitCode").asInt()).isZero();
        assertThat(res.path("project").asText()).isEqualTo("fake-dotnet");
    }
}
