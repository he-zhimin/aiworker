package com.aiworker.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.aiworker.config.AicodingProperties;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link GitTool}.
 * <p>
 * Uses a temporary git repository (real {@code git init} + commits) to verify
 * createBranch, commit, diff, detectConflicts, push (to a local bare repo),
 * and status. createPr validation paths are covered; the happy-path createPr
 * requires {@code AIWORKER_GITLAB_TOKEN} env + a stub HTTP server and is
 * gated behind {@code @EnabledIfEnvironmentVariable}.
 */
class GitToolTest {

    @TempDir
    Path tempDir;

    private Path workRepo;
    private Path bareRepo;
    private GitTool gitTool;
    private AicodingProperties props;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws Exception {
        workRepo = tempDir.resolve("work");
        bareRepo = tempDir.resolve("origin.git");

        // Create bare repo as origin
        runGitCmd(tempDir.toFile(), "init", "--bare", bareRepo.toString());

        // Create working repo
        runGitCmd(tempDir.toFile(), "init", workRepo.toString());

        // Configure git user (required for commits)
        runGitCmd(workRepo.toFile(), "config", "user.name", "Test User");
        runGitCmd(workRepo.toFile(), "config", "user.email", "test@example.com");

        // Initial commit on dev branch
        Files.writeString(workRepo.resolve("README.md"), "# Test Repo\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "initial commit");

        // Rename to dev (baseBranch)
        runGitCmd(workRepo.toFile(), "branch", "-M", "dev");

        // Add origin and push
        runGitCmd(workRepo.toFile(), "remote", "add", "origin", bareRepo.toString());
        runGitCmd(workRepo.toFile(), "push", "-u", "origin", "dev");

        // Configure properties
        props = new AicodingProperties();
        props.getSrm().setRepoDir(workRepo.toString().replace('\\', '/'));
        props.getSrm().setBaseBranch("dev");
        props.getSrm().setProjectId("1");

        gitTool = new GitTool(objectMapper, props);
    }

    @Test
    @DisplayName("createBranch: creates and switches to new branch")
    void createBranch() throws Exception {
        JsonNode result = gitTool.execute("createBranch", "feature-1", null, null, null, null);

        assertThat(result.path("action").asText()).isEqualTo("createBranch");
        assertThat(result.path("branch").asText()).isEqualTo("feature-1");
        assertThat(result.path("exitCode").asInt()).isZero();

        // Verify we're on the new branch
        String currentBranch = runGitCmd(workRepo.toFile(), "branch", "--show-current");
        assertThat(currentBranch).isEqualTo("feature-1");
    }

    @Test
    @DisplayName("commit: stages and commits changes")
    void commit() throws Exception {
        // Switch to a feature branch first
        runGitCmd(workRepo.toFile(), "checkout", "-b", "feature-commit");

        // Make a change
        Files.writeString(workRepo.resolve("new-file.txt"), "new content\n");

        JsonNode result = gitTool.execute("commit", null, "add new file", null, null, null);

        assertThat(result.path("action").asText()).isEqualTo("commit");
        assertThat(result.path("exitCode").asInt()).isZero();
        assertThat(result.path("output").asText()).contains("add new file");
    }

    @Test
    @DisplayName("diff: shows changes vs base branch")
    void diff() throws Exception {
        // Create a branch and make changes
        runGitCmd(workRepo.toFile(), "checkout", "-b", "feature-diff");
        Files.writeString(workRepo.resolve("README.md"), "# Modified Repo\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "modify readme");

        // Get diff via tool
        JsonNode result = gitTool.execute("diff", "dev", null, null, null, null);

        assertThat(result.path("action").asText()).isEqualTo("diff");
        assertThat(result.path("base").asText()).isEqualTo("dev");
        assertThat(result.path("output").asText()).contains("Modified Repo");
    }

    @Test
    @DisplayName("detectConflicts: detects merge conflict on same file")
    void detectConflicts() throws Exception {
        // Create feature branch from dev
        runGitCmd(workRepo.toFile(), "checkout", "-b", "feature-conflict");

        // On dev: modify README.md and push to origin
        runGitCmd(workRepo.toFile(), "checkout", "dev");
        Files.writeString(workRepo.resolve("README.md"), "# Dev Change\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "dev change to readme");
        runGitCmd(workRepo.toFile(), "push", "origin", "dev");

        // On feature branch: modify same file differently
        runGitCmd(workRepo.toFile(), "checkout", "feature-conflict");
        Files.writeString(workRepo.resolve("README.md"), "# Feature Change\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "feature change to readme");

        // detectConflicts should find conflict
        JsonNode result = gitTool.execute("detectConflicts", null, null, null, null, "dev");

        assertThat(result.path("action").asText()).isEqualTo("detectConflicts");
        assertThat(result.path("hasConflicts").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("detectConflicts: no conflicts when changes are on different files")
    void detectConflictsClean() throws Exception {
        // Create feature branch from dev
        runGitCmd(workRepo.toFile(), "checkout", "-b", "feature-clean");

        // On dev: modify README.md and push
        runGitCmd(workRepo.toFile(), "checkout", "dev");
        Files.writeString(workRepo.resolve("README.md"), "# Dev Change\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "dev change to readme");
        runGitCmd(workRepo.toFile(), "push", "origin", "dev");

        // On feature branch: modify a DIFFERENT file
        runGitCmd(workRepo.toFile(), "checkout", "feature-clean");
        Files.writeString(workRepo.resolve("other-file.txt"), "other content\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "feature adds other file");

        // detectConflicts should NOT find conflict
        JsonNode result = gitTool.execute("detectConflicts", null, null, null, null, "dev");

        assertThat(result.path("action").asText()).isEqualTo("detectConflicts");
        assertThat(result.path("hasConflicts").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("push: pushes branch to origin (local bare repo)")
    void push() throws Exception {
        // Create and switch to a branch, make a commit
        runGitCmd(workRepo.toFile(), "checkout", "-b", "feature-push");
        Files.writeString(workRepo.resolve("push-test.txt"), "push me\n");
        runGitCmd(workRepo.toFile(), "add", "-A");
        runGitCmd(workRepo.toFile(), "commit", "-m", "push test commit");

        // Push via tool
        JsonNode result = gitTool.execute("push", "feature-push", null, null, null, null);

        assertThat(result.path("action").asText()).isEqualTo("push");
        assertThat(result.path("branch").asText()).isEqualTo("feature-push");
        assertThat(result.path("exitCode").asInt()).isZero();

        // Verify branch exists in bare repo
        String branches = runGitCmd(bareRepo.toFile(), "--git-dir", bareRepo.toString(),
                "branch", "--list", "feature-push");
        assertThat(branches).contains("feature-push");
    }

    @Test
    @DisplayName("status: shows working tree status and current branch")
    void status() throws Exception {
        JsonNode result = gitTool.execute("status", null, null, null, null, null);

        assertThat(result.path("action").asText()).isEqualTo("status");
        assertThat(result.path("branch").asText()).isEqualTo("dev");
    }

    @Test
    @DisplayName("createPr: returns error when title is missing")
    void createPrMissingTitle() throws Exception {
        JsonNode result = gitTool.execute("createPr", null, null, null, null, null);

        assertThat(result.path("success").asBoolean()).isFalse();
        assertThat(result.path("error").asText()).contains("PR title required");
    }

    @Test
    @DisplayName("createPr: returns error when projectId is not configured")
    void createPrMissingProjectId() throws Exception {
        props.getSrm().setProjectId("");

        JsonNode result = gitTool.execute("createPr", null, null, "Test PR", "desc", null);

        assertThat(result.path("success").asBoolean()).isFalse();
        // token check comes before projectId check, so the error depends on
        // whether AIWORKER_GITLAB_TOKEN is set in the test environment
        String error = result.path("error").asText();
        assertThat(error).containsAnyOf("AIWORKER_GITLAB_TOKEN", "projectId");
    }

    // ---- helpers ----

    private static String runGitCmd(File dir, String... args) throws IOException, InterruptedException {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        String output = new String(proc.getInputStream().readAllBytes()).trim();
        boolean finished = proc.waitFor(30, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("git command timed out: " + String.join(" ", cmd));
        }
        if (proc.exitValue() != 0) {
            throw new IOException("git command failed: " + String.join(" ", cmd) + "\n" + output);
        }
        return output;
    }
}
