package com.aiworker.tool.builtin;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.service.CodeProjectService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end guard for git_ops on a plain local repository: no GitLab host,
 * project id or remote is needed for read-only operations.
 */
class GitToolExecutionTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private GitTool toolFor(CodeProjectEntity project) {
        CodeProjectService service = mock(CodeProjectService.class);
        when(service.resolveForAgent(isNull(), any())).thenReturn(project);
        return new GitTool(objectMapper, service, new PullRequestProviderFactory(List.of()));
    }

    private CodeProjectEntity project(Path repo) {
        CodeProjectEntity project = new CodeProjectEntity();
        project.setName("fake");
        project.setSlug("fake");
        project.setLocalPath(repo.toString());
        project.setDefaultBranch("main");
        project.setProvider("none");
        return project;
    }

    private void git(Path repo, String... args) throws Exception {
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(repo.toFile());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        proc.getInputStream().readAllBytes();
        assertThat(proc.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(proc.exitValue()).as("git %s", String.join(" ", args)).isZero();
    }

    @Test
    @DisplayName("status works on a plain local repo without any remote")
    void statusOnPlainRepo(@TempDir Path tmp) throws Exception {
        git(tmp, "init");
        git(tmp, "checkout", "-b", "main");
        JsonNode res = toolFor(project(tmp)).execute(
                "status", null, null, null, null, null, null, null);

        assertThat(res.path("exitCode").asInt()).isZero();
        assertThat(res.path("branch").asText()).isEqualTo("main");
        assertThat(res.path("project").asText()).isEqualTo("fake");
    }

    @Test
    @DisplayName("commit runs against local repo only")
    void commitAndDiff(@TempDir Path tmp) throws Exception {
        git(tmp, "init");
        git(tmp, "checkout", "-b", "main");
        git(tmp, "config", "user.email", "test@example.com");
        git(tmp, "config", "user.name", "test");
        java.nio.file.Files.writeString(tmp.resolve("a.txt"), "hello");

        GitTool tool = toolFor(project(tmp));
        JsonNode res = tool.execute("commit", null, "init", null, null, null, null, null);

        assertThat(res.path("exitCode").asInt()).isZero();
        assertThat(res.path("project").asText()).isEqualTo("fake");
    }
}
