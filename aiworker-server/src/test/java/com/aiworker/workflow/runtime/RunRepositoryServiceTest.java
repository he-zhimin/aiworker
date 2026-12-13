package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.aiworker.security.credentials.CredentialResolver;
import com.aiworker.security.credentials.ProjectCredentialSource;
import com.aiworker.security.credentials.ProjectCredentialSource.ProjectCredential;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class RunRepositoryServiceTest {

    @TempDir Path tempDir;

    private RunWorkspaceService runWorkspace;

    @BeforeEach
    void setUp() {
        assumeGit();
        runWorkspace = new RunWorkspaceService(tempDir.resolve("runs").toString(), true);
    }

    @Test
    void cloneLocalFileRepositoryIntoRunWorkspace() throws Exception {
        Path source = seedRepository();
        RunRepositoryService service = service(true);

        List<Path> checkedOut = service.checkout(9L, 77L, List.of(
                new RunRepositoryService.RepositorySpec("app", source.toUri().toString(), null)));

        assertEquals(1, checkedOut.size());
        Path repo = runWorkspace.resolveExisting(9L, 77L).resolve("repos/app");
        assertEquals(repo.toRealPath(), checkedOut.get(0).toRealPath());
        assertEquals("v1", Files.readString(repo.resolve("README.md")).trim());
    }

    @Test
    void checkoutDetachedRefSelectsThatCommit() throws Exception {
        Path source = seedRepository();
        String firstCommit = gitOutput(source, "rev-parse", "HEAD");
        Files.writeString(source.resolve("README.md"), "v2\n");
        git(source, "add", "README.md");
        git(source, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "second");

        RunRepositoryService service = service(true);
        List<Path> checkedOut = service.checkout(9L, 78L, List.of(
                new RunRepositoryService.RepositorySpec("app", source.toUri().toString(), firstCommit)));

        Path repo = checkedOut.get(0);
        assertEquals(firstCommit, gitOutput(repo, "rev-parse", "HEAD"));
        assertEquals("v1", Files.readString(repo.resolve("README.md")).trim());
    }

    @Test
    void rejectsNameTraversalAndNonHttpsUrl() throws Exception {
        Path source = seedRepository();
        String fileUrl = source.toUri().toString();
        RunRepositoryService strict = service(false);

        assertThrows(IllegalArgumentException.class, () -> strict.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("../evil", fileUrl, null))));
        assertThrows(IllegalArgumentException.class, () -> strict.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("a/b", fileUrl, null))));
        assertThrows(IllegalArgumentException.class, () -> strict.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("app", "http://example.com/a.git", null))));
        assertThrows(IllegalArgumentException.class, () -> strict.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("app", fileUrl, null))));
        assertThrows(IllegalArgumentException.class, () -> strict.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("app", "https://example.com/a.git", "-x"))));

        RunRepositoryService permissive = service(true);
        assertThrows(IllegalArgumentException.class, () -> permissive.checkout(9L, 79L,
                List.of(new RunRepositoryService.RepositorySpec("app", "ssh://example.com/a.git", null))));
        List<RunRepositoryService.RepositorySpec> tooMany = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            tooMany.add(new RunRepositoryService.RepositorySpec("r" + i, fileUrl, null));
        }
        assertThrows(IllegalArgumentException.class, () -> permissive.checkout(9L, 79L, tooMany));
    }

    @Test
    void duplicateRepositoryNamesAreRejected() throws Exception {
        Path source = seedRepository();
        String fileUrl = source.toUri().toString();
        RunRepositoryService service = service(true);

        assertThrows(IllegalArgumentException.class, () -> service.checkout(9L, 80L, List.of(
                new RunRepositoryService.RepositorySpec("app", fileUrl, null),
                new RunRepositoryService.RepositorySpec("app", fileUrl, null))));
    }

    @Test
    void tokenNeverAppearsInLogsOrCommandErrors() throws Exception {
        assertEquals("https://***@host/x.git", GitCommandRunner.redact("https://user:secret@host/x.git", "secret"));
        assertFalse(GitCommandRunner.redact("token=abc123 failed", "abc123").contains("abc123"));

        String command = System.getProperty("os.name").startsWith("Windows")
                ? "cmd /c echo https://user:supersecret@host/x.git && exit 1"
                : "sh -c 'echo https://user:supersecret@host/x.git; exit 1'";
        GitCommandRunner runner = new GitCommandRunner();
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> runner.run(tempDir, List.of(command), null, java.time.Duration.ofSeconds(30)));
        assertFalse(error.getMessage().contains("supersecret"));
        assertTrue(error.getMessage().contains("***"));
    }

    @Test
    void checkoutUsesWorkspaceScopedGitToken() throws Exception {
        Path source = seedRepository();
        AtomicReference<String> seenToken = new AtomicReference<>();
        GitCommandRunner recorder = new GitCommandRunner() {
            @Override
            public String run(Path workingDir, List<String> command, String token, Duration timeout) {
                seenToken.set(token);
                return "";
            }
        };
        CredentialResolver resolver = new CredentialResolver(key ->
                "AIWORKER_GIT_TOKEN_WS_9".equals(key) ? "workspace-token" : "global-token");
        RunRepositoryService service = new RunRepositoryService(runWorkspace, recorder, true, 120, resolver);

        service.checkout(9L, 81L, List.of(
                new RunRepositoryService.RepositorySpec("app", source.toUri().toString(), null)));

        assertEquals("workspace-token", seenToken.get());
    }

    @Test
    void checkoutResolvesTokenByRepoUrl() {
        AtomicReference<String> seenToken = new AtomicReference<>();
        GitCommandRunner recorder = new GitCommandRunner() {
            @Override
            public String run(Path workingDir, List<String> command, String token, Duration timeout) {
                seenToken.set(token);
                return "";
            }
        };
        CredentialResolver resolver = new CredentialResolver(key -> null, new ProjectCredentialSource() {
            @Override
            public ProjectCredential byProjectId(long workspaceId, long projectId) {
                return null;
            }

            @Override
            public ProjectCredential byRepoUrl(long workspaceId, String repoUrl) {
                return "https://example.com/x.git".equals(repoUrl)
                        ? new ProjectCredential(7L, "bot", "repo-token") : null;
            }
        });
        RunRepositoryService service = new RunRepositoryService(runWorkspace, recorder, true, 120, resolver);

        service.checkout(9L, 82L, List.of(
                new RunRepositoryService.RepositorySpec("app", "https://example.com/x.git", null)));

        assertEquals("repo-token", seenToken.get());
    }

    private RunRepositoryService service(boolean allowLocal) {
        return new RunRepositoryService(runWorkspace, new GitCommandRunner(), allowLocal, 120);
    }

    private Path seedRepository() throws Exception {
        Path source = Files.createDirectories(tempDir.resolve("source-" + System.nanoTime()));
        git(source, "init", "-q");
        Files.writeString(source.resolve("README.md"), "v1\n");
        git(source, "add", "README.md");
        git(source, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "first");
        return source;
    }

    private static void assumeGit() {
        try {
            Process process = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
            Assumptions.assumeTrue(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0,
                    "git executable unavailable");
        } catch (IOException | InterruptedException e) {
            Assumptions.assumeTrue(false, "git executable unavailable: " + e.getMessage());
        }
    }

    private static void git(Path cwd, String... args) throws Exception {
        String output = gitOutput(cwd, args);
        assertNotNull(output);
    }

    private static String gitOutput(Path cwd, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(cwd.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        assertEquals(0, exit, "git " + String.join(" ", args) + " failed: " + output);
        return output.trim();
    }
}
