package com.aiworker.tool.builtin;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.exception.aiworkerException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private GitTool tool(CodeProjectService service) {
        return new GitTool(objectMapper, service, new PullRequestProviderFactory(List.of()));
    }

    private CodeProjectEntity project(Path localPath) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setName("demo");
        project.setSlug("demo");
        if (localPath != null) {
            project.setLocalPath(localPath.toString());
        }
        return project;
    }

    @Test
    void noAgentContext_failsWithActionableError() throws Exception {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any()))
                .thenThrow(new aiworkerException("无法解析代码项目：当前会话未绑定员工（缺少 agentId）"));

        JsonNode res = tool(service).execute("status", null, null, null, null, null, null, null);

        assertFalse(res.path("success").asBoolean(true));
        assertTrue(res.path("error").asText().contains("未绑定员工"), res.path("error").asText());
    }

    @Test
    void projectWithoutLocalPath_failsWithActionableError() throws Exception {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project(null));

        JsonNode res = tool(service).execute("status", null, null, null, null, null, null, null);

        assertFalse(res.path("success").asBoolean(true));
        assertTrue(res.path("error").asText().contains("local_path"), res.path("error").asText());
    }

    @Test
    void unknownAction_listsValidActions(@TempDir Path tmp) throws Exception {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project(tmp));

        JsonNode res = tool(service).execute("nonsense", null, null, null, null, null, null, null);

        assertFalse(res.path("success").asBoolean(true));
        assertTrue(res.path("error").asText().contains("Unknown action"), res.path("error").asText());
    }

    @Test
    void createPrWithoutProvider_failsWithActionableError(@TempDir Path tmp) throws Exception {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project(tmp));

        JsonNode res = tool(service).execute("createPr", null, null, "title", null, null, null, null);

        assertFalse(res.path("success").asBoolean(true));
        assertTrue(res.path("error").asText().contains("provider"), res.path("error").asText());
    }
}
