package com.aiworker.workflow.api;

import com.aiworker.workflow.runtime.GitCommandRunner;
import org.springframework.stereotype.Service;

import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Read-only SCM snapshot for a run workspace: branch/status, diff stat and
 * the last five commits, per checked-out repository. The run root itself is
 * inspected when it is a git repository; otherwise {@code repos/*} entries
 * are (the layout used by multi-repo checkout). Never authenticates, never
 * mutates the working tree.
 */
@Service
public class RunScmService {

    private static final int MAX_TEXT_CHARS = 20_000;

    private final GitCommandRunner git;

    public RunScmService() {
        this(new GitCommandRunner());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public RunScmService(GitCommandRunner git) {
        this.git = git;
    }

    public record ScmRepo(String name, String status, String diffStat, String log) {
    }

    public record ScmSnapshot(boolean repository, List<ScmRepo> repos) {
        public ScmSnapshot {
            repos = repos == null ? List.of() : List.copyOf(repos);
        }
    }

    public ScmSnapshot inspect(Path runDir) {
        List<NamedRepo> roots = repositories(runDir);
        if (roots.isEmpty()) {
            return new ScmSnapshot(false, List.of());
        }
        List<ScmRepo> repos = new ArrayList<>(roots.size());
        for (NamedRepo repo : roots) {
            repos.add(new ScmRepo(repo.name(),
                    run(repo.path(), "status", "-sb"),
                    run(repo.path(), "diff", "--stat"),
                    run(repo.path(), "log", "-5", "--oneline")));
        }
        return new ScmSnapshot(true, repos);
    }

    private List<NamedRepo> repositories(Path runDir) {
        List<NamedRepo> roots = new ArrayList<>();
        if (isGitDir(runDir)) {
            roots.add(new NamedRepo(".", runDir));
            return roots;
        }
        Path reposDir = runDir.resolve("repos");
        if (!Files.isDirectory(reposDir)) {
            return roots;
        }
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(reposDir)) {
            for (Path child : stream) {
                if (Files.isDirectory(child) && isGitDir(child)) {
                    children.add(child);
                }
            }
        } catch (Exception e) {
            return roots;
        }
        children.sort(Comparator.comparing(path -> path.getFileName().toString()));
        for (Path child : children) {
            roots.add(new NamedRepo(child.getFileName().toString(), child));
        }
        return roots;
    }

    private static boolean isGitDir(Path dir) {
        return Files.isDirectory(dir) && Files.isDirectory(dir.resolve(".git"));
    }

    private String run(Path workingDir, String... args) {
        List<String> command = new ArrayList<>(args.length + 1);
        command.add("git");
        command.addAll(List.of(args));
        try {
            String output = git.run(workingDir, command, null, java.time.Duration.ofSeconds(15));
            return truncate(output == null ? "" : output.trim());
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String truncate(String text) {
        return text.length() <= MAX_TEXT_CHARS ? text : text.substring(0, MAX_TEXT_CHARS);
    }

    private record NamedRepo(String name, Path path) {
    }
}
