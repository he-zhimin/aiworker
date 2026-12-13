package com.aiworker.tool.builtin;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.security.credentials.CredentialResolver;
import com.aiworker.security.credentials.ProjectCredentialSource;
import com.aiworker.security.credentials.ProjectCredentialSource.ProjectCredential;
import com.aiworker.workflow.runtime.GitCommandRunner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class GitToolCredentialTest {

    @TempDir Path tempDir;

    private static final String TOKEN = "glpat-db-token-1234";

    private final CodeProjectService projects = mock(CodeProjectService.class);
    private final Map<String, String> env = new HashMap<>();
    private final RecordingRunner runner = new RecordingRunner();
    private CodeProjectEntity project;
    private GitTool tool;

    private static class RecordingRunner extends GitCommandRunner {
        String token;
        List<String> command;
        RuntimeException failure;

        @Override
        public String run(Path workingDir, List<String> command, String token, Duration timeout) {
            this.token = token;
            this.command = command;
            if (failure != null) throw failure;
            if (command.contains("branch") && command.contains("--show-current")) {
                return "feature/x\n";
            }
            return "";
        }
    }

    @BeforeEach
    void setUp() {
        project = new CodeProjectEntity();
        project.setId(7L);
        project.setName("repo");
        project.setSlug("repo");
        project.setLocalPath(tempDir.toString());
        project.setDefaultBranch("main");
        project.setSourceBranch("prd");
        project.setTargetBranch("main");
        project.setProvider("gitlab");
        when(projects.resolveForAgent(isNull(), any())).thenReturn(project);
        when(projects.workspaceIdOf(project)).thenReturn(9L);

        ProjectCredentialSource source = new ProjectCredentialSource() {
            @Override
            public ProjectCredential byProjectId(long workspaceId, long projectId) {
                return new ProjectCredential(projectId, "bot", TOKEN);
            }

            @Override
            public ProjectCredential byRepoUrl(long workspaceId, String repoUrl) {
                return null;
            }
        };
        tool = new GitTool(new ObjectMapper(), projects, new PullRequestProviderFactory(List.of()),
                new CredentialResolver(env::get, source), runner);
    }

    @Test
    void pushUsesProjectDatabaseToken() throws Exception {
        JsonNode result = tool.execute("push", "feature/x", null, null, null, null, null, null);

        assertEquals(0, result.path("exitCode").asInt());
        assertEquals(TOKEN, runner.token);
        assertTrue(runner.command.contains("push"));
    }

    @Test
    void createPrUsesResolverTokenNotRawEnv() throws Exception {
        PullRequestProvider provider = mock(PullRequestProvider.class);
        PullRequestProviderFactory factory = mock(PullRequestProviderFactory.class);
        when(factory.resolve(project)).thenReturn(provider);
        when(provider.create(eq(project), any(), eq(TOKEN))).thenReturn(PullRequestResult.ok(11, "https://mr/11"));
        GitTool withProvider = new GitTool(new ObjectMapper(), projects, factory,
                new CredentialResolver(env::get, new ProjectCredentialSource() {
                    @Override
                    public ProjectCredential byProjectId(long workspaceId, long projectId) {
                        return new ProjectCredential(projectId, "bot", TOKEN);
                    }

                    @Override
                    public ProjectCredential byRepoUrl(long workspaceId, String repoUrl) {
                        return null;
                    }
                }), runner);

        JsonNode result = withProvider.execute("createPr", null, null, "title", "desc", null, null, null);

        assertTrue(result.path("success").asBoolean());
        verify(provider).create(eq(project), any(), eq(TOKEN));
    }

    @Test
    void gitErrorsAreRedacted() throws Exception {
        runner.failure = new IllegalStateException("fatal: auth failed with " + TOKEN);

        JsonNode result = tool.execute("push", "feature/x", null, null, null, null, null, null);

        assertEquals(-1, result.path("exitCode").asInt());
        assertFalse(result.path("output").asText().contains(TOKEN));
        assertTrue(result.path("output").asText().contains("***"));
    }
}
