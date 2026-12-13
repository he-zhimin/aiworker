package com.aiworker.workflow.runtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Clones the repositories a run declares into {@code {runWorkspace}/repos/{name}}.
 * Only https URLs are accepted unless local repositories are explicitly
 * enabled for tests or offline deployments. Validation runs for all specs
 * before the first clone so a rejected input never leaves a partial checkout.
 */
@Service
public class RunRepositoryService {

    static final int MAX_REPOSITORIES = 8;
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern REF_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/@^~{}-]*");

    private final RunWorkspaceService runWorkspace;
    private final GitCommandRunner git;
    private final boolean allowLocalRepositories;
    private final Duration timeout;
    private final com.aiworker.security.credentials.CredentialResolver credentials;

    public RunRepositoryService(RunWorkspaceService runWorkspace, GitCommandRunner git,
                                @Value("${aiworker.workflow.git.allow-local-repos:false}") boolean allowLocalRepositories,
                                @Value("${aiworker.workflow.git.timeout-seconds:120}") long timeoutSeconds) {
        this(runWorkspace, git, allowLocalRepositories, timeoutSeconds,
                new com.aiworker.security.credentials.CredentialResolver());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RunRepositoryService(RunWorkspaceService runWorkspace, GitCommandRunner git,
                                @Value("${aiworker.workflow.git.allow-local-repos:false}") boolean allowLocalRepositories,
                                @Value("${aiworker.workflow.git.timeout-seconds:120}") long timeoutSeconds,
                                com.aiworker.security.credentials.CredentialResolver credentials) {
        this.runWorkspace = runWorkspace;
        this.git = git;
        this.allowLocalRepositories = allowLocalRepositories;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.credentials = credentials;
    }

    public List<Path> checkout(long workspaceId, long runId, List<RepositorySpec> repos) {
        if (repos == null || repos.isEmpty()) return List.of();
        if (repos.size() > MAX_REPOSITORIES) {
            throw new IllegalArgumentException("too many repositories: count=" + repos.size()
                    + ", max=" + MAX_REPOSITORIES);
        }
        validateAll(repos);
        Path runDir = runWorkspace.ensure(workspaceId, runId);
        Path reposDir = prepareReposDir(runDir, workspaceId, runId);
        List<Path> checkedOut = new ArrayList<>(repos.size());
        for (RepositorySpec repo : repos) {
            Path target = reposDir.resolve(repo.name());
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("repository checkout already exists: workspaceId="
                        + workspaceId + ", runId=" + runId + ", name=" + repo.name());
            }
            try {
                List<String> clone = new ArrayList<>(List.of("git", "clone", "--quiet"));
                clone.add(repo.url());
                clone.add(target.toString());
                String token = credentials.gitToken(workspaceId, repo.url());
                git.run(runDir, clone, token, timeout);
                if (repo.ref() != null && !repo.ref().isBlank()) {
                    git.run(target, List.of("git", "checkout", "--detach", "--quiet", repo.ref()),
                            null, timeout);
                }
            } catch (RuntimeException e) {
                deleteQuietly(target);
                throw new IllegalStateException("repository checkout failed: workspaceId=" + workspaceId
                        + ", runId=" + runId + ", name=" + repo.name() + ": " + e.getMessage(), e);
            }
            checkedOut.add(target);
        }
        return checkedOut;
    }

    private void validateAll(List<RepositorySpec> repos) {
        Set<String> names = new HashSet<>();
        for (RepositorySpec repo : repos) {
            if (repo == null) {
                throw new IllegalArgumentException("repository spec must not be null");
            }
            String name = repo.name();
            if (name == null || !NAME_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException("invalid repository name: " + name
                        + " (allowed: [A-Za-z0-9._-]{1,64})");
            }
            if (!names.add(name)) {
                throw new IllegalArgumentException("duplicate repository name: " + name);
            }
            validateUrl(repo.url(), name);
            validateRef(repo.ref(), name);
        }
    }

    private void validateUrl(String url, String name) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("repository url is required: name=" + name);
        }
        if (url.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("repository url contains control characters: name=" + name);
        }
        boolean https = url.startsWith("https://") && url.length() > "https://".length();
        boolean local = allowLocalRepositories && url.startsWith("file://") && url.length() > "file://".length();
        if (!https && !local) {
            throw new IllegalArgumentException("unsupported repository url: name=" + name + ", url="
                    + GitCommandRunner.redact(url, null)
                    + " (allowed: https://" + (allowLocalRepositories ? " or file://" : "") + ")");
        }
    }

    private static void validateRef(String ref, String name) {
        if (ref == null || ref.isBlank()) return;
        if (!REF_PATTERN.matcher(ref).matches()) {
            throw new IllegalArgumentException("invalid repository ref: name=" + name + ", ref=" + ref);
        }
    }

    private static Path prepareReposDir(Path runDir, long workspaceId, long runId) {
        Path reposDir = runDir.resolve("repos");
        try {
            Files.createDirectories(reposDir);
            Path real = reposDir.toRealPath();
            if (!real.getParent().equals(runDir) || Files.isSymbolicLink(reposDir)) {
                throw new IllegalStateException("repos dir escapes run workspace: workspaceId=" + workspaceId
                        + ", runId=" + runId + ", path=" + real);
            }
            return real;
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare repos dir: workspaceId=" + workspaceId
                    + ", runId=" + runId, e);
        }
    }

    private static void deleteQuietly(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) return;
        try (var paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best-effort cleanup of a failed clone
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup of a failed clone
        }
    }

    public record RepositorySpec(String name, String url, String ref) {
    }
}
