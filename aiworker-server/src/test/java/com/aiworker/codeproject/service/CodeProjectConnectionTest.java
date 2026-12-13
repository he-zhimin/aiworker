package com.aiworker.codeproject.service;

import com.aiworker.agent.AgentService;
import com.aiworker.codeproject.api.GitConnectionResult;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.repository.CodeProjectMapper;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.repository.BusinessDomainMapper;
import com.aiworker.exception.aiworkerException;
import com.aiworker.security.credentials.CredentialCipher;
import com.aiworker.security.credentials.CredentialResolver;
import com.aiworker.workflow.runtime.GitCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodeProjectConnectionTest {

    @TempDir Path tempDir;

    @Test
    void localRepositoryProbeReturnsHeadCount() throws Exception {
        Path source = seedRepository();
        CodeProjectService service = serviceWith(source.toUri().toString());

        GitConnectionResult result = service.testConnection(7L, 9L);

        assertTrue(result.ok(), result.message());
        assertEquals(1, result.headCount());
    }

    @Test
    void crossWorkspaceProbeIsNotFound() throws Exception {
        Path source = seedRepository();
        CodeProjectService service = serviceWith(source.toUri().toString());

        aiworkerException error = assertThrows(aiworkerException.class,
                () -> service.testConnection(7L, 8L));
        assertEquals(404, error.getCode());
    }

    @Test
    void missingRepoUrlIsReportedWithoutRunningGit() throws Exception {
        CodeProjectService service = serviceWith(null);

        GitConnectionResult result = service.testConnection(7L, 9L);

        assertFalse(result.ok());
        assertTrue(result.message().contains("url"));
        assertNull(result.headCount());
    }

    private CodeProjectService serviceWith(String repoUrl) {
        CodeProjectMapper mapper = mock(CodeProjectMapper.class);
        BusinessDomainMapper domains = mock(BusinessDomainMapper.class);
        CodeProjectEntity project = new CodeProjectEntity();
        project.setId(7L);
        project.setBusinessDomainId(1L);
        project.setRepoUrl(repoUrl);
        project.setLocalPath(tempDir.toString());
        BusinessDomainEntity domain = new BusinessDomainEntity();
        domain.setId(1L);
        domain.setWorkspaceId(9L);
        when(mapper.selectById(7L)).thenReturn(project);
        when(domains.selectById(1L)).thenReturn(domain);
        return new CodeProjectService(mapper, mock(AgentService.class), domains,
                new CredentialCipher("", ""), new CredentialResolver(), new GitCommandRunner(), true, 15);
    }

    private Path seedRepository() throws Exception {
        Path source = Files.createDirectories(tempDir.resolve("source-" + System.nanoTime()));
        git(source, "init", "-q");
        Files.writeString(source.resolve("README.md"), "v1\n");
        git(source, "add", "README.md");
        git(source, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "first");
        return source;
    }

    private static void git(Path cwd, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(cwd.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git timed out");
        assertEquals(0, process.exitValue(), "git " + String.join(" ", args) + " failed: " + output);
    }
}
