package com.aiworker.tool.builtin;

import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.pr.PullRequestProvider;
import com.aiworker.codeproject.pr.PullRequestProviderFactory;
import com.aiworker.codeproject.pr.PullRequestResult;
import com.aiworker.codeproject.pr.PullRequestSpec;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.exception.aiworkerException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Git operations tool — exposes atomic Git operations for AI coding agents.
 * <p>
 * All operations execute in the resolved code project's {@code local_path}.
 * The project comes from the executing agent's business domain (default
 * project) or an explicit {@code project} slug; no machine-global repository
 * path, remote host or project id is assumed. PR/MR creation goes through the
 * project's {@code provider} (gitlab / github / gitea) with a token from the
 * {@code AIWORKER_PR_TOKEN} environment variable.
 * <p>
 * Actions:
 * <ul>
 *   <li>{@code createBranch} — create/switch to a branch (base = project default branch)</li>
 *   <li>{@code status} — show working tree status</li>
 *   <li>{@code diff} — show diff (optionally vs target branch)</li>
 *   <li>{@code commit} — stage all changes and commit with message</li>
 *   <li>{@code push} — push current branch to origin</li>
 *   <li>{@code createPr} — create a merge/pull request on the configured provider</li>
 *   <li>{@code rebase} — rebase current branch onto the target branch</li>
 *   <li>{@code detectConflicts} — detect merge conflicts vs target (dry-run)</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GitTool {

    private final ObjectMapper objectMapper;
    private final CodeProjectService codeProjectService;
    private final PullRequestProviderFactory providerFactory;

    @Tool(name = "git_ops", description = """
        Git operations for AI coding workflow.
        Actions:
        - listBranches: show all local branches and remote branches (origin/*)
        - switch: switch to an existing branch (creates tracking from origin if needed)
        - createBranch: create and checkout a local branch based on the project default branch
        - status: show working tree status and current branch
        - diff: show three-dot diff vs target (default: project default branch)
        - commit: stage all changes and commit with message
        - push: push current branch to origin
        - createPr: create a merge/pull request on the project's configured PR platform
        - rebase: rebase current branch onto the target branch
        - detectConflicts: detect merge conflicts vs target (dry-run)
        The project is resolved from the agent's business domain (its default project);
        pass project=<slug> to pick another project of the same domain.
        """)
    public JsonNode execute(
            @ToolParam(description = "Action to perform") String action,
            @ToolParam(description = "Branch name (for createBranch/switch/push)") String branch,
            @ToolParam(description = "Commit message (for commit)") String message,
            @ToolParam(description = "PR/MR title (for createPr)") String title,
            @ToolParam(description = "PR/MR description (for createPr)") String description,
            @ToolParam(description = "Target branch (for diff/rebase/detectConflicts/createPr; default: project default branch)") String targetBranch,
            @ToolParam(description = "Code project slug (optional; defaults to the domain default)") String projectSlug,
            @Nullable ToolContext ctx
    ) throws IOException, InterruptedException {
        log.info("[git_ops] action={}, branch={}, targetBranch={}, project={}",
                action, branch, targetBranch, projectSlug);

        CodeProjectEntity project;
        File repoDir;
        try {
            project = codeProjectService.resolveForAgent(agentId(ctx), projectSlug);
            repoDir = requireRepoDir(project);
        } catch (aiworkerException e) {
            return errorResult(e.getMessage());
        }

        String act = action == null ? "" : action.toLowerCase(Locale.ROOT);
        return switch (act) {
            case "listbranches" -> listBranches(project, repoDir);
            case "switch" -> switchTo(project, repoDir, branch);
            case "createbranch" -> createBranch(project, repoDir, branch);
            case "status" -> status(project, repoDir);
            case "diff" -> diff(project, repoDir, targetBranch);
            case "commit" -> commit(project, repoDir, message);
            case "push" -> push(project, repoDir, branch);
            case "createpr" -> createPr(project, repoDir, title, description, targetBranch);
            case "rebase" -> rebase(project, repoDir, targetBranch);
            case "detectconflicts" -> detectConflicts(project, repoDir, targetBranch);
            default -> errorResult("Unknown action: " + action
                    + ". Valid: listBranches,switch,createBranch,status,diff,commit,push,createPr,rebase,detectConflicts");
        };
    }

    // ==================== 项目解析 ====================

    private static Long agentId(ToolContext ctx) {
        return ctx == null ? null : ChatOrigin.from(ctx).agentId();
    }

    private File requireRepoDir(CodeProjectEntity project) {
        String path = project.getLocalPath();
        if (path == null || path.isBlank()) {
            throw new aiworkerException("代码项目「" + project.getName() + "」(slug=" + project.getSlug()
                    + ") 未配置 local_path（本地仓库目录）");
        }
        File dir = new File(path);
        if (!dir.isDirectory()) {
            throw new aiworkerException("代码项目「" + project.getName() + "」的 local_path 不存在或不是目录："
                    + path);
        }
        return dir;
    }

    private String baseBranch(CodeProjectEntity project) {
        String b = project.getDefaultBranch();
        return b == null || b.isBlank() ? "main" : b.trim();
    }

    private String target(String targetBranch, CodeProjectEntity project) {
        return targetBranch != null && !targetBranch.isBlank() ? targetBranch.trim() : baseBranch(project);
    }

    // ==================== Git 命令 ====================

    private ProcessResult runGit(File repoDir, List<String> args, long timeoutSecs)
            throws IOException, InterruptedException {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(repoDir);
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

    private JsonNode createBranch(CodeProjectEntity project, File repoDir, String branch)
            throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for createBranch");
        }
        String base = baseBranch(project);
        runGit(repoDir, List.of("fetch", "origin", base), 30);
        ProcessResult checkout = runGit(repoDir,
                List.of("checkout", "-B", branch, "origin/" + base), 30);
        if (checkout.exitCode != 0) {
            checkout = runGit(repoDir, List.of("checkout", branch), 30);
        }
        return resultMap("action", "createBranch", "project", project.getSlug(),
                "branch", branch, "exitCode", checkout.exitCode, "output", checkout.output);
    }

    private JsonNode listBranches(CodeProjectEntity project, File repoDir)
            throws IOException, InterruptedException {
        runGit(repoDir, List.of("fetch", "origin", "--prune"), 30);
        ProcessResult local = runGit(repoDir, List.of("branch", "--format=%(refname:short)"), 30);
        ProcessResult remote = runGit(repoDir, List.of("branch", "-r", "--format=%(refname:short)"), 30);
        String current = runGit(repoDir, List.of("branch", "--show-current"), 10).output.trim();
        return resultMap("action", "listBranches", "project", project.getSlug(),
                "current", current,
                "local", local.output,
                "remote", remote.output,
                "baseBranch", baseBranch(project));
    }

    private JsonNode switchTo(CodeProjectEntity project, File repoDir, String branch)
            throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for switch");
        }
        ProcessResult res = runGit(repoDir, List.of("checkout", branch), 30);
        if (res.exitCode != 0) {
            res = runGit(repoDir, List.of("checkout", "-b", branch, "origin/" + branch), 30);
        }
        return resultMap("action", "switch", "project", project.getSlug(),
                "branch", branch, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode status(CodeProjectEntity project, File repoDir) throws IOException, InterruptedException {
        ProcessResult res = runGit(repoDir, List.of("status", "--porcelain"), 30);
        String current = runGit(repoDir, List.of("branch", "--show-current"), 10).output.trim();
        return resultMap("action", "status", "project", project.getSlug(),
                "branch", current, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode diff(CodeProjectEntity project, File repoDir, String targetBranch)
            throws IOException, InterruptedException {
        String base = target(targetBranch, project);
        ProcessResult res = runGit(repoDir, List.of("diff", base + "..."), 30);
        return resultMap("action", "diff", "project", project.getSlug(),
                "base", base, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode commit(CodeProjectEntity project, File repoDir, String message)
            throws IOException, InterruptedException {
        if (message == null || message.isBlank()) {
            return errorResult("commit message required");
        }
        ProcessResult add = runGit(repoDir, List.of("add", "-A"), 30);
        if (add.exitCode != 0) {
            return resultMap("action", "commit", "project", project.getSlug(),
                    "step", "add", "exitCode", add.exitCode, "output", add.output);
        }
        ProcessResult commit = runGit(repoDir, List.of("commit", "-m", message), 60);
        return resultMap("action", "commit", "project", project.getSlug(),
                "exitCode", commit.exitCode, "output", commit.output);
    }

    private JsonNode push(CodeProjectEntity project, File repoDir, String branch)
            throws IOException, InterruptedException {
        if (branch == null || branch.isBlank()) {
            return errorResult("branch name required for push");
        }
        ProcessResult res = runGit(repoDir, List.of("push", "-u", "origin", branch), 60);
        return resultMap("action", "push", "project", project.getSlug(),
                "branch", branch, "exitCode", res.exitCode, "output", res.output);
    }

    private JsonNode createPr(CodeProjectEntity project, File repoDir, String title,
                              String description, String targetBranch)
            throws IOException, InterruptedException {
        if (title == null || title.isBlank()) {
            return errorResult("PR title required");
        }
        PullRequestProvider provider = providerFactory.resolve(project);
        if (provider == null) {
            return errorResult("代码项目「" + project.getName() + "」的 provider="
                    + (project.getProvider() == null || project.getProvider().isBlank()
                        ? "未配置" : project.getProvider())
                    + " 不支持自动创建 PR（当前可用：" + String.join("/", providerFactory.supported())
                    + "），请在代码项目档案中配置 provider 与 provider_project_ref");
        }
        String token = resolvePrToken();
        if (token == null) {
            return errorResult("未设置 PR 访问令牌：请设置环境变量 AIWORKER_PR_TOKEN"
                    + "（兼容旧变量 AIWORKER_GITLAB_TOKEN）");
        }

        ProcessResult branchRes = runGit(repoDir, List.of("branch", "--show-current"), 10);
        String sourceBranch = branchRes.output.trim();
        if (sourceBranch.isEmpty()) {
            return errorResult("Could not determine current branch");
        }
        String targetBranchResolved = target(targetBranch, project);

        PullRequestResult result = provider.create(project,
                new PullRequestSpec(sourceBranch, targetBranchResolved, title, description), token);
        if (!result.success()) {
            return resultMap("action", "createPr", "project", project.getSlug(), "success", false,
                    "branch", sourceBranch, "target", targetBranchResolved,
                    "statusCode", result.statusCode(), "error", result.error());
        }
        return resultMap("action", "createPr", "project", project.getSlug(), "success", true,
                "branch", sourceBranch, "target", targetBranchResolved,
                "prNumber", result.number(), "prUrl", result.url());
    }

    private String resolvePrToken() {
        String token = System.getenv("AIWORKER_PR_TOKEN");
        if (token != null && !token.isBlank()) {
            return token;
        }
        token = System.getenv("AIWORKER_GITLAB_TOKEN");
        if (token != null && !token.isBlank()) {
            log.warn("[git_ops] AIWORKER_GITLAB_TOKEN is deprecated; set AIWORKER_PR_TOKEN instead");
            return token;
        }
        return null;
    }

    private JsonNode rebase(CodeProjectEntity project, File repoDir, String targetBranch)
            throws IOException, InterruptedException {
        String t = target(targetBranch, project);
        runGit(repoDir, List.of("fetch", "origin", t), 30);
        ProcessResult res = runGit(repoDir, List.of("rebase", "origin/" + t), 60);
        if (res.exitCode != 0) {
            ProcessResult status = runGit(repoDir, List.of("status", "--porcelain"), 10);
            boolean hasConflicts = status.output.contains("UU") || status.output.contains("AA");
            return resultMap("action", "rebase", "project", project.getSlug(),
                    "target", t, "exitCode", res.exitCode,
                    "conflicts", hasConflicts, "output", res.output);
        }
        return resultMap("action", "rebase", "project", project.getSlug(),
                "target", t, "exitCode", 0, "output", "Rebase successful");
    }

    private JsonNode detectConflicts(CodeProjectEntity project, File repoDir, String targetBranch)
            throws IOException, InterruptedException {
        String t = target(targetBranch, project);
        runGit(repoDir, List.of("fetch", "origin", t), 30);
        ProcessResult merge = runGit(repoDir,
                List.of("merge", "--no-commit", "--no-ff", "origin/" + t), 60);
        boolean hasConflicts = merge.exitCode != 0;
        runGit(repoDir, List.of("merge", "--abort"), 10);
        return resultMap("action", "detectConflicts", "project", project.getSlug(),
                "target", t, "hasConflicts", hasConflicts,
                "exitCode", merge.exitCode, "output", merge.output);
    }

    // ==================== 结果 ====================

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
