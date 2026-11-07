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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.aiworker.config.AicodingProperties;

/**
 * Git operations tool — exposes atomic Git operations for AI coding agents.
 * <p>
 * All operations execute in the configured repository directory
 * ({@code ai-coding.srm.repo-dir}, default {@code D:/repos/srm/sdk-project-impl-extend}).
 * Write operations (commit, push, createPr) are gated by the tool guard
 * (require_approval) so a human can review before mutating the remote.
 * <p>
 * Actions:
 * <ul>
 *   <li>{@code createBranch} — create/switch to a branch (base = configured baseBranch)</li>
 *   <li>{@code status} — show working tree status</li>
 *   <li>{@code diff} — show diff (optionally vs baseBranch)</li>
 *   <li>{@code commit} — stage all changes and commit with message</li>
 *   <li>{@code push} — push current branch to origin</li>
 *   <li>{@code createPr} — create GitLab Merge Request via REST API</li>
 *   <li>{@code rebase} — rebase current branch onto baseBranch</li>
 *   <li>{@code detectConflicts} — detect merge conflicts vs baseBranch (dry-run)</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GitTool {

    private final ObjectMapper objectMapper;
    private final AicodingProperties props;

    private File repoDir() {
        return new File(props.getSrm().getRepoDir());
    }

    private String baseBranch() {
        return props.getSrm().getBaseBranch();
    }

    private String gitlabUrl() {
        return props.getSrm().getGitlabUrl();
    }

    private String projectId() {
        return props.getSrm().getProjectId();
    }

    private String gitlabToken() {
        return System.getenv("AIWORKER_GITLAB_TOKEN");
    }

    /**
     * Execute a git command in the repository directory.
     */
    private ProcessResult runGit(List<String> args, long timeoutSecs) throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(repoDir());
        pb.redirectErrorStream(true);
        Process proc = pb.start();

        String stdout = new String(proc.getInputStream().readAllBytes());
        boolean finished = proc.waitFor(timeoutSecs, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("git " + args + " timed out after " + timeoutSecs + "s");
        }
        return new ProcessResult(proc.exitValue(), stdout.trim());
    }

    /**
     * Execute a shell command (for curl etc.) in the repository directory.
     */
    private ProcessResult runShell(String command, long timeoutSecs) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder("cmd.exe", "/c", command);
        pb.directory(repoDir());
        pb.redirectErrorStream(true);
        Process proc = pb.start();

        String stdout = new String(proc.getInputStream().readAllBytes());
        boolean finished = proc.waitFor(timeoutSecs, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("shell command timed out after " + timeoutSecs + "s");
        }
        return new ProcessResult(proc.exitValue(), stdout.trim());
    }

    /**
     * Git operations — action determines which sub-command runs.
     */
    @Tool(name = "git_ops", description = """
        Git operations for AI coding workflow.
        Actions:
        - listBranches: show all local branches and remote branches (origin/*)
        - switch: switch to an existing branch (creates tracking from origin if needed)
        - createBranch: create and checkout a local branch based on baseBranch
        - status: show working tree status and current branch
        - diff: show three-dot diff vs specified base (default: baseBranch)
        - commit: stage all changes and commit with message
        - push: push current branch to origin
        - createPr: create GitLab Merge Request via REST API
        - rebase: rebase current branch onto baseBranch
        - detectConflicts: detect merge conflicts vs baseBranch (dry-run)
        """)
    public JsonNode execute(
            @ToolParam(description = "Action to perform") String action,
            @ToolParam(description = "Branch name (for createBranch/push/rebase/detectConflicts)") String branch,
            @ToolParam(description = "Commit message (for commit)") String message,
            @ToolParam(description = "PR title (for createPr)") String title,
            @ToolParam(description = "PR description (for createPr)") String description,
            @ToolParam(description = "Target branch for rebase/detectConflicts (default: baseBranch)") String targetBranch
    ) throws IOException, InterruptedException {
        log.info("[git_ops] action={}, branch={}, targetBranch={}", action, branch, targetBranch);

        return switch (action.toLowerCase()) {
            case "listbranches" -> listBranches();
            case "switch" -> switchTo(branch);
            case "createbranch" -> createBranch(branch);
            case "status" -> status();
            case "diff" -> diff(branch);
            case "commit" -> commit(message);
            case "push" -> push(branch);
            case "createpr" -> createPr(title, description);
            case "rebase" -> rebase(targetBranch);
            case "detectconflicts" -> detectConflicts(targetBranch);
            default -> errorResult("Unknown action: " + action
                    + ". Valid: listBranches,switch,createBranch,status,diff,commit,push,createPr,rebase,detectConflicts");
        };
    }

    private JsonNode createBranch(String branch) throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for createBranch");
        }
        // Ensure base branch exists locally
        runGit(List.of("fetch", "origin", baseBranch()), 30);
        // Create or switch
        ProcessResult checkout = runGit(List.of("checkout", "-B", branch, "origin/" + baseBranch()), 30);
        if (checkout.exitCode != 0) {
            // Branch may already exist, try simple checkout
            checkout = runGit(List.of("checkout", branch), 30);
        }
        return resultMap("action", "createBranch", "branch", branch, "exitCode", checkout.exitCode, "output", checkout.output);
    }

    private JsonNode listBranches() throws IOException, InterruptedException {
        runGit(List.of("fetch", "origin", "--prune"), 30);
        ProcessResult local = runGit(List.of("branch", "--format=%(refname:short)"), 30);
        ProcessResult remote = runGit(List.of("branch", "-r", "--format=%(refname:short)"), 30);
        String current = runGit(List.of("branch", "--show-current"), 10).output.trim();
        return resultMap("action", "listBranches",
                "current", current,
                "local", local.output,
                "remote", remote.output,
                "baseBranch", baseBranch());
    }

    private JsonNode switchTo(String branch) throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for switch");
        }
        // Try checkout directly first
        ProcessResult res = runGit(List.of("checkout", branch), 30);
        if (res.exitCode != 0) {
            // Track from origin
            res = runGit(List.of("checkout", "-b", branch, "origin/" + branch), 30);
        }
        return resultMap("action", "switch", "branch", branch, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode status() throws IOException, InterruptedException {
        ProcessResult res = runGit(List.of("status", "--porcelain"), 30);
        String current = runGit(List.of("branch", "--show-current"), 10).output.trim();
        return resultMap("action", "status", "branch", current, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode diff(String branch) throws IOException, InterruptedException {
        String base = branch != null && !branch.isBlank() ? branch : baseBranch();
        ProcessResult res = runGit(List.of("diff", base + "..."), 30);
        return resultMap("action", "diff", "base", base, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode commit(String message) throws IOException, InterruptedException {
        if (message == null || message.isBlank()) {
            return errorResult("commit message required");
        }
        ProcessResult add = runGit(List.of("add", "-A"), 30);
        if (add.exitCode != 0) {
            return resultMap("action", "commit", "step", "add", "exitCode", add.exitCode, "output", add.output);
        }
        ProcessResult commit = runGit(List.of("commit", "-m", message), 60);
        return resultMap("action", "commit", "exitCode", commit.exitCode, "output", commit.output);
    }

    private JsonNode push(String branch) throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for push");
        }
        ProcessResult res = runGit(List.of("push", "-u", "origin", branch), 60);
        return resultMap("action", "push", "branch", branch, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode createPr(String title, String description) throws IOException, InterruptedException {
        if (title == null || title.isBlank()) {
            return errorResult("PR title required");
        }
        String token = gitlabToken();
        if (token == null || token.isBlank()) {
            return errorResult("AIWORKER_GITLAB_TOKEN env var not set");
        }
        String projectIdStr = projectId();
        if (projectIdStr == null || projectIdStr.isBlank()) {
            return errorResult("ai-coding.srm.projectId not configured");
        }

        // Get current branch name
        ProcessResult branchRes = runGit(List.of("branch", "--show-current"), 10);
        String sourceBranch = branchRes.output.trim();
        if (sourceBranch.isEmpty()) {
            return errorResult("Could not determine current branch");
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("source_branch", sourceBranch);
        body.put("target_branch", baseBranch());
        body.put("title", title);
        if (description != null && !description.isBlank()) {
            body.put("description", description);
        }
        body.put("remove_source_branch", true);

        String url = gitlabUrl() + "/api/v4/projects/" + projectIdStr + "/merge_requests";
        String cmd = String.format(
                "curl -s -X POST \"%s\" -H \"PRIVATE-TOKEN: %s\" -H \"Content-Type: application/json\" -d '%s'",
                url, token, body.toString().replace("'", "'\\''"));

        ProcessResult res = runShell(cmd, 30);
        JsonNode response = objectMapper.readTree(res.output);
        if (res.exitCode != 0 || response.has("message")) {
            return resultMap("action", "createPr", "success", false, "branch", sourceBranch,
                    "error", response.path("message").asText(res.output));
        }
        return resultMap("action", "createPr", "success", true, "branch", sourceBranch,
                "mrIid", response.path("iid").asInt(-1), "mrUrl", response.path("web_url").asText(""));
    }

    private JsonNode rebase(String targetBranch) throws IOException, InterruptedException {
        String target = targetBranch != null && !targetBranch.isBlank() ? targetBranch : baseBranch();
        // Fetch target first
        runGit(List.of("fetch", "origin", target), 30);
        ProcessResult res = runGit(List.of("rebase", "origin/" + target), 60);
        if (res.exitCode != 0) {
            // Check if there are conflicts
            ProcessResult status = runGit(List.of("status", "--porcelain"), 10);
            boolean hasConflicts = status.output.contains("UU") || status.output.contains("AA");
            return resultMap("action", "rebase", "target", target, "exitCode", res.exitCode,
                    "conflicts", hasConflicts, "output", res.output);
        }
        return resultMap("action", "rebase", "target", target, "exitCode", 0, "output", "Rebase successful");
    }

    private JsonNode detectConflicts(String targetBranch) throws IOException, InterruptedException {
        String target = targetBranch != null && !targetBranch.isBlank() ? targetBranch : baseBranch();
        runGit(List.of("fetch", "origin", target), 30);
        // Dry-run merge
        ProcessResult merge = runGit(List.of("merge", "--no-commit", "--no-ff", "origin/" + target), 60);
        boolean hasConflicts = merge.exitCode != 0;
        // Abort the merge
        runGit(List.of("merge", "--abort"), 10);
        return resultMap("action", "detectConflicts", "target", target, "hasConflicts", hasConflicts,
                "exitCode", merge.exitCode, "output", merge.output);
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

    private record ProcessResult(int exitCode, String output) {}
}