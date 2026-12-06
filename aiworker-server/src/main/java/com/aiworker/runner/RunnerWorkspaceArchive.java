package com.aiworker.runner;

import com.aiworker.workflow.runtime.RunWorkspaceLayout;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Ships a run workspace to a remote runner as a zip and imports the resulting
 * workspace back. Import is staged in a sibling directory and swapped in only
 * after every entry passed containment checks, so a malicious or truncated
 * archive never damages the live workspace.
 */
@Service
public class RunnerWorkspaceArchive {

    private static final int MAX_ENTRIES = 10_000;

    private final RunWorkspaceService workspaces;
    private final long maxArchiveBytes;

    public RunnerWorkspaceArchive(RunWorkspaceService workspaces,
                                  @Value("${aiworker.workflow.remote.max-archive-bytes:134217728}") long maxArchiveBytes) {
        this.workspaces = workspaces;
        this.maxArchiveBytes = maxArchiveBytes;
    }

    public byte[] export(long workspaceId, long runId) {
        Path dir = workspaces.resolveExisting(workspaceId, runId);
        List<Path> files = new ArrayList<>();
        long[] total = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (Files.isSymbolicLink(file)) {
                        throw new IllegalArgumentException("workspace archive contains symlink: runId="
                                + runId + ", path=" + dir.relativize(file));
                    }
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        return FileVisitResult.CONTINUE;
                    }
                    total[0] += Files.size(file);
                    if (total[0] > maxArchiveBytes) {
                        throw new IllegalArgumentException("workspace archive too large: runId=" + runId
                                + ", bytes=" + total[0] + ", maxBytes=" + maxArchiveBytes);
                    }
                    files.add(file);
                    return FileVisitResult.CONTINUE;
                }
            });
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                for (Path file : files) {
                    String name = dir.relativize(file).toString().replace('\\', '/');
                    zip.putNextEntry(new ZipEntry(name));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
            byte[] bytes = out.toByteArray();
            if (bytes.length > maxArchiveBytes) {
                throw new IllegalArgumentException("workspace archive too large: runId=" + runId
                        + ", bytes=" + bytes.length + ", maxBytes=" + maxArchiveBytes);
            }
            return bytes;
        } catch (IOException e) {
            throw new IllegalStateException("cannot export run workspace: workspaceId="
                    + workspaceId + ", runId=" + runId, e);
        }
    }

    public void importArchive(long workspaceId, long runId, InputStream in) {
        Path target = workspaces.ensure(workspaceId, runId);
        Path staging = null;
        Path backup = null;
        try {
            staging = Files.createTempDirectory(target.getParent(), runId + ".import-");
            extract(in, staging, runId);
            backup = target.getParent().resolve(runId + ".import-backup-" + UUID.randomUUID());
            Files.move(target, backup);
            try {
                Files.move(staging, target);
            } catch (IOException moveFailure) {
                Files.move(backup, target);
                throw moveFailure;
            }
            deleteTree(backup);
            backup = null;
            staging = null;
        } catch (IOException e) {
            throw new IllegalStateException("cannot import run workspace: workspaceId="
                    + workspaceId + ", runId=" + runId + ": " + e.getMessage(), e);
        } finally {
            if (staging != null) deleteQuietly(staging);
            if (backup != null && !Files.exists(target) && Files.exists(backup)) {
                try {
                    Files.move(backup, target);
                } catch (IOException ignored) {
                    // The original error is more useful than the restore error.
                }
            }
            if (backup != null) deleteQuietly(backup);
        }
    }

    private void extract(InputStream in, Path staging, long runId) throws IOException {
        byte[] bytes = in.readAllBytes();
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
            throw new IllegalArgumentException("not a zip archive: runId=" + runId
                    + ", bytes=" + bytes.length);
        }
        long total = 0;
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("workspace archive has too many entries: runId="
                            + runId + ", maxEntries=" + MAX_ENTRIES);
                }
                String name = entry.getName().replace('\\', '/');
                if (name.isBlank() || name.equals("/")) {
                    continue;
                }
                Path resolved;
                try {
                    resolved = RunWorkspaceLayout.resolveContained(staging, name);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("unsafe workspace archive entry: runId=" + runId
                            + ", entry=" + name + ", reason=" + e.getMessage());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                    continue;
                }
                Files.createDirectories(resolved.getParent());
                long copied = copyBounded(zip, resolved, maxArchiveBytes - total);
                total += copied;
                if (total > maxArchiveBytes) {
                    throw new IllegalArgumentException("workspace archive exceeds maxBytes: runId="
                            + runId + ", bytes=" + total + ", maxBytes=" + maxArchiveBytes);
                }
            }
        }
    }

    private static long copyBounded(InputStream in, Path target, long remaining) throws IOException {
        try (OutputStream out = Files.newOutputStream(target)) {
            byte[] buffer = new byte[8192];
            long copied = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                copied += read;
                if (copied > remaining) {
                    throw new IllegalArgumentException("workspace archive exceeds maxBytes while extracting: path="
                            + target.getFileName() + ", maxRemainingBytes=" + remaining);
                }
                out.write(buffer, 0, read);
            }
            return copied;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            deleteTree(path);
        } catch (IOException ignored) {
            // Best effort cleanup of staging/backup directories.
        }
    }

    private static void deleteTree(Path path) throws IOException {
        if (path == null || !Files.exists(path)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
