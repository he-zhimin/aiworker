package com.aiworker.tool.builtin;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.exception.aiworkerException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Configuration guards for {@link BuildTool}: missing project/profile data must
 * produce an actionable error instead of spawning a build against a default
 * machine path.
 */
class BuildToolConfigGuardTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private BuildTool tool(CodeProjectService service) {
        return new BuildTool(objectMapper, service);
    }

    private CodeProjectEntity project(Path localPath) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setName("demo");
        project.setSlug("demo");
        project.setBuildSystem("none");
        if (localPath != null) {
            project.setLocalPath(localPath.toString());
        }
        return project;
    }

    @Test
    @DisplayName("no agent binding: error explains the missing agentId")
    void noAgentBinding() {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any()))
                .thenThrow(new aiworkerException("无法解析代码项目：当前会话未绑定员工（缺少 agentId）"));

        JsonNode result = tool(service).execute("compile", null, null, null, null);

        assertThat(result.path("success").asBoolean()).isFalse();
        assertThat(result.path("error").asText()).contains("未绑定员工");
    }

    @Test
    @DisplayName("local_path missing: error names local_path")
    void missingLocalPath() {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project(null));

        JsonNode result = tool(service).execute("compile", null, null, null, null);

        assertThat(result.path("error").asText()).contains("local_path");
    }

    @Test
    @DisplayName("build_system none: error tells how to configure it")
    void unconfiguredBuildSystem(@TempDir Path tmp) {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project(tmp));

        JsonNode result = tool(service).execute("compile", null, null, null, null);

        assertThat(result.path("success").asBoolean()).isFalse();
        assertThat(result.path("error").asText())
                .contains("build_system")
                .contains("build_command");
    }

    @Test
    @DisplayName("command template tokenizer keeps quoted arguments together")
    void tokenizerRespectsQuotes() {
        List<String> tokens = BuildTool.tokenize("mvn -Dfoo=\"bar baz\" {action}");

        assertThat(tokens).containsExactly("mvn", "-Dfoo=bar baz", "{action}");
    }
}
