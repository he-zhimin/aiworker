package com.aiworker.workflow.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunScmServiceTest {

    @TempDir
    Path runDir;

    private final RunScmService service = new RunScmService();

    @Test
    void reportsNoRepositoryForPlainDirectory() {
        RunScmService.ScmSnapshot snapshot = service.inspect(runDir);

        assertFalse(snapshot.repository());
        assertTrue(snapshot.repos().isEmpty());
    }

    @Test
    void reportsStatusDiffAndLogForGitRepository() throws Exception {
        initRepo(runDir);
        Files.writeString(runDir.resolve("readme.txt"), "changed content", StandardCharsets.UTF_8);

        RunScmService.ScmSnapshot snapshot = service.inspect(runDir);

        assertTrue(snapshot.repository());
        assertEquals(1, snapshot.repos().size());
        RunScmService.ScmRepo repo = snapshot.repos().get(0);
        assertEquals(".", repo.name());
        assertTrue(repo.status().contains("readme.txt"), repo.status());
        assertTrue(repo.diffStat().contains("readme.txt"), repo.diffStat());
        assertTrue(repo.log().contains("initial commit"), repo.log());
    }

    @Test
    void includesNestedReposUnderReposDirectory() throws Exception {
        Path checkout = Files.createDirectories(runDir.resolve("repos").resolve("api"));
        initRepo(checkout);

        RunScmService.ScmSnapshot snapshot = service.inspect(runDir);

        assertTrue(snapshot.repository());
        List<RunScmService.ScmRepo> repos = snapshot.repos();
        assertEquals(1, repos.size());
        assertEquals("api", repos.get(0).name());
    }

    private static void initRepo(Path dir) throws Exception {
        git(dir, "init", "-q");
        git(dir, "config", "user.email", "test@example.com");
        git(dir, "config", "user.name", "Test");
        Files.writeString(dir.resolve("readme.txt"), "hello", StandardCharsets.UTF_8);
        git(dir, "add", ".");
        git(dir, "commit", "-q", "-m", "initial commit");
    }

    private static void git(Path dir, String... args) throws Exception {
        List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git timed out: " + command);
        assertEquals(0, process.exitValue(), "git failed: " + output);
    }
}
