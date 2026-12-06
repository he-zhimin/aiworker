package com.aiworker.workflow.runtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

@Service
public class RunWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceService.class);

    private final Path root;
    private final boolean enabled;

    public RunWorkspaceService(
            @Value("${aiworker.workflow.run-workspace.root:${java.io.tmpdir}/aiworker-runs}") String root,
            @Value("${aiworker.workflow.run-workspace.enabled:true}") boolean enabled) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /** Absolute root shared by run workspaces, checkpoints and previews. */
    public Path root() {
        return root;
    }

    public Path ensure(long workspaceId, long runId) {
        requireEnabled();
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        try {
            Path realRoot = Files.createDirectories(root).toRealPath();
            Path realWs = Files.createDirectories(realRoot.resolve(Long.toString(workspaceId))).toRealPath();
            if (!realWs.startsWith(realRoot) || !realWs.getParent().equals(realRoot)) {
                throw new IllegalStateException("run workspace escapes root: " + realWs);
            }
            Path realRun = Files.createDirectories(realWs.resolve(Long.toString(runId))).toRealPath();
            if (!realRun.startsWith(realWs) || !realRun.getParent().equals(realWs)) {
                throw new IllegalStateException("run directory escapes workspace: " + realRun);
            }
            return realRun;
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare run workspace workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    public Path resolveExisting(long workspaceId, long runId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        Path candidate = root.resolve(Long.toString(workspaceId)).resolve(Long.toString(runId));
        try {
            if (!Files.isDirectory(candidate)) {
                throw new IllegalStateException("run workspace missing: workspaceId="
                        + workspaceId + ", runId=" + runId);
            }
            return candidate.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("run workspace unreadable: workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    public void delete(long workspaceId, long runId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        Path candidate = root.resolve(Long.toString(workspaceId)).resolve(Long.toString(runId));
        deleteContained(candidate, 2, "run workspace workspaceId=" + workspaceId + ", runId=" + runId);
    }

    /** Removes the checkpoint tree for a run without touching the run workspace itself. */
    public void deleteCheckpoints(long workspaceId, long runId) {
        requirePositive(workspaceId, "workspaceId");
        requirePositive(runId, "runId");
        Path candidate = root.resolve(".checkpoints")
                .resolve(Long.toString(workspaceId)).resolve(Long.toString(runId));
        deleteContained(candidate, 3, "checkpoints workspaceId=" + workspaceId + ", runId=" + runId);
    }

    private void deleteContained(Path candidate, int levelsBelowRoot, String description) {
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) return;
        Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("run workspace root unreadable: " + root, e);
        }
        if (Files.isSymbolicLink(candidate)) {
            throw new IllegalStateException("refusing to delete symlinked " + description + ": " + candidate);
        }
        try {
            Path real = candidate.toRealPath();
            Path expected = real;
            for (int i = 0; i < levelsBelowRoot; i++) {
                expected = expected.getParent();
            }
            if (!real.startsWith(realRoot) || expected == null || !expected.equals(realRoot)) {
                throw new IllegalStateException("refusing to delete outside run root: " + real);
            }
            deleteTree(real);
        } catch (IOException e) {
            throw new IllegalStateException("cannot delete " + description + ", path=" + candidate, e);
        }
    }

    private static void deleteTree(Path real) throws IOException {
        Files.walkFileTree(real, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException exc)
                    throws IOException {
                if (exc != null) throw exc;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Run workspace directories present on disk; symlinked/junction entries are skipped. */
    public java.util.List<RunDirRef> listRunDirs() {
        if (!Files.isDirectory(root)) return java.util.List.of();
        Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException e) {
            throw new IllegalStateException("run workspace root unreadable: " + root, e);
        }
        java.util.List<RunDirRef> out = new java.util.ArrayList<>();
        try (DirectoryStream<Path> workspaces = Files.newDirectoryStream(realRoot)) {
            for (Path workspaceDir : workspaces) {
                Long workspaceId = numericName(workspaceDir);
                if (workspaceId == null || !isRealChild(realRoot, workspaceDir)) continue;
                Path realWorkspace = workspaceDir.toRealPath();
                try (DirectoryStream<Path> runDirs = Files.newDirectoryStream(realWorkspace)) {
                    for (Path runDir : runDirs) {
                        Long runId = numericName(runDir);
                        if (runId == null || !isRealChild(realWorkspace, runDir)) continue;
                        out.add(new RunDirRef(workspaceId, runId, runDir));
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot list run workspaces under " + root, e);
        }
        return out;
    }

    private static Long numericName(Path dir) {
        String name = dir.getFileName().toString();
        try {
            long value = Long.parseLong(name);
            return value > 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isRealChild(Path realParent, Path child) throws IOException {
        if (Files.isSymbolicLink(child) || !Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        return child.toRealPath().getParent().equals(realParent);
    }

    public record RunDirRef(long workspaceId, long runId, Path path) {
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new IllegalStateException("run workspace is disabled by aiworker.workflow.run-workspace.enabled");
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive: " + value);
    }
}
