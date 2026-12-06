package com.aiworker.workflow.runtime;

import com.aiworker.workflow.repository.RunPreviewMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Publishes a directory from a run workspace as a read-only static preview.
 * The source tree is copied without following links into
 * {@code {root}/.previews/{workspaceId}/{runId}/{previewId}} and a synthetic
 * {@code index.html} directory listing is generated when the source has no
 * index. Serving resolves the newest preview for the caller's workspace only,
 * enforces the expiry timestamp, and rejects absolute or traversal paths.
 */
@Service
public class RunPreviewService {

    private static final Logger log = LoggerFactory.getLogger(RunPreviewService.class);

    private final RunPreviewMapper previews;
    private final RunWorkspaceService runWorkspace;
    private final boolean enabled;
    private final long ttlHours;
    private final long maxBytes;
    private final Clock clock;

    @Autowired
    public RunPreviewService(RunPreviewMapper previews, RunWorkspaceService runWorkspace,
                             @Value("${aiworker.workflow.preview.enabled:false}") boolean enabled,
                             @Value("${aiworker.workflow.preview.ttl-hours:24}") long ttlHours,
                             @Value("${aiworker.workflow.preview.max-bytes:134217728}") long maxBytes) {
        this(previews, runWorkspace, enabled, ttlHours, maxBytes, Clock.systemUTC());
    }

    public RunPreviewService(RunPreviewMapper previews, RunWorkspaceService runWorkspace,
                             boolean enabled, long ttlHours, long maxBytes, Clock clock) {
        this.previews = previews;
        this.runWorkspace = runWorkspace;
        this.enabled = enabled;
        this.ttlHours = ttlHours;
        this.maxBytes = maxBytes;
        this.clock = clock;
    }

    public RunPreviewEntity publish(long runId, long workspaceId, String relativeDir) {
        requireEnabled();
        requirePositive(runId, "runId");
        requirePositive(workspaceId, "workspaceId");
        Path source = resolveSource(runId, workspaceId, relativeDir);
        long id = IdWorker.getId();
        Path runPreviewDir = previewRunDir(workspaceId, runId);
        Path target = runPreviewDir.resolve(Long.toString(id));
        Path tmp = runPreviewDir.resolve(id + ".tmp");
        try {
            long[] totals = copyInto(source, tmp, runId, workspaceId);
            if (!Files.exists(tmp.resolve("index.html"))) {
                Files.writeString(tmp.resolve("index.html"), listing(tmp));
            }

            Instant now = clock.instant();
            RunPreviewEntity entity = new RunPreviewEntity();
            entity.setId(id);
            entity.setRunId(runId);
            entity.setWorkspaceId(workspaceId);
            entity.setState("ready");
            entity.setSourceRelativeDir(relativeDir == null ? "" : relativeDir);
            entity.setRelativeDir(relativeDir(workspaceId, runId, id));
            entity.setFileCount((int) totals[0]);
            entity.setByteSize(totals[1]);
            entity.setCreateTime(now);
            entity.setExpiresAt(ttlHours > 0 ? now.plus(Duration.ofHours(ttlHours)) : null);

            moveIntoPlace(tmp, target);
            try {
                previews.insert(entity);
            } catch (RuntimeException e) {
                deleteQuietly(target);
                throw new IllegalStateException("cannot persist preview metadata: runId=" + runId
                        + ", workspaceId=" + workspaceId + ", previewId=" + id, e);
            }
            return entity;
        } catch (IOException e) {
            deleteQuietly(tmp);
            throw new IllegalStateException("cannot publish preview: runId=" + runId
                    + ", workspaceId=" + workspaceId, e);
        } catch (RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
    }

    public Path resolve(long runId, long workspaceId, String path) {
        requireEnabled();
        requirePositive(runId, "runId");
        requirePositive(workspaceId, "workspaceId");
        RunPreviewEntity entity = previews.selectOne(new LambdaQueryWrapper<RunPreviewEntity>()
                .eq(RunPreviewEntity::getRunId, runId)
                .eq(RunPreviewEntity::getWorkspaceId, workspaceId)
                .orderByDesc(RunPreviewEntity::getCreateTime)
                .orderByDesc(RunPreviewEntity::getId)
                .last("LIMIT 1"));
        if (entity == null || !Objects.equals(runId, entity.getRunId())
                || !Objects.equals(workspaceId, entity.getWorkspaceId())) {
            throw new IllegalArgumentException("preview not found: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
        Instant expiresAt = entity.getExpiresAt();
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
            deletePreview(entity);
            throw new PreviewGoneException("preview expired: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", previewId=" + entity.getId());
        }
        Path dir = resolvePreviewDir(entity);
        String relative = path == null ? "" : path.trim();
        if (relative.isEmpty() || "/".equals(relative)) {
            relative = "index.html";
        } else if (relative.startsWith("/")) {
            throw new IllegalArgumentException("path_absolute:" + path);
        }
        return RunWorkspaceLayout.resolveExistingFile(dir, relative);
    }

    private Path resolveSource(long runId, long workspaceId, String relativeDir) {
        Path runDir = runWorkspace.resolveExisting(workspaceId, runId);
        if (relativeDir == null || relativeDir.isBlank() || "/".equals(relativeDir.trim())) {
            return runDir;
        }
        Path source = RunWorkspaceLayout.resolveContained(runDir, relativeDir);
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("preview source missing: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", relativeDir=" + relativeDir);
        }
        if (Files.isSymbolicLink(source)) {
            throw new IllegalArgumentException("preview source is a symbolic link: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", relativeDir=" + relativeDir);
        }
        try {
            Path real = source.toRealPath();
            if (!real.startsWith(runDir.toRealPath()) || !real.getParent().startsWith(runDir.toRealPath())) {
                throw new IllegalArgumentException("preview source escapes run workspace: runId=" + runId
                        + ", workspaceId=" + workspaceId + ", relativeDir=" + relativeDir);
            }
            return real;
        } catch (IOException e) {
            throw new IllegalArgumentException("preview source unreadable: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", relativeDir=" + relativeDir, e);
        }
    }

    private long[] copyInto(Path source, Path tmp, long runId, long workspaceId) throws IOException {
        Path realSource = source.toRealPath();
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                requireContained(realSource, dir, runId, workspaceId);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isSymbolicLink() || Files.isSymbolicLink(file)) {
                    throw new IllegalStateException("preview refuses symbolic link: runId=" + runId
                            + ", workspaceId=" + workspaceId + ", path=" + source.relativize(file));
                }
                if (!attrs.isRegularFile()) {
                    throw new IllegalStateException("preview refuses non-regular file: runId=" + runId
                            + ", workspaceId=" + workspaceId + ", path=" + source.relativize(file));
                }
                requireContained(realSource, file, runId, workspaceId);
                files.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparing(file -> manifestPath(source, file)));

        long total = 0;
        for (Path file : files) {
            total += Files.size(file);
            if (total > maxBytes) {
                throw new IllegalStateException("preview exceeds max bytes: runId=" + runId
                        + ", workspaceId=" + workspaceId + ", maxBytes=" + maxBytes);
            }
        }

        Files.createDirectories(tmp);
        for (Path file : files) {
            Path dest = tmp.resolve(manifestPath(source, file));
            Files.createDirectories(dest.getParent());
            Files.copy(file, dest, StandardCopyOption.REPLACE_EXISTING);
        }
        return new long[] {files.size(), total};
    }

    private String listing(Path tmp) throws IOException {
        List<String> names = new ArrayList<>();
        Files.walkFileTree(tmp, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                names.add(manifestPath(tmp, file));
                return FileVisitResult.CONTINUE;
            }
        });
        names.sort(Comparator.naturalOrder());
        StringBuilder html = new StringBuilder("<!doctype html><html><head><meta charset=\"utf-8\">")
                .append("<title>Preview</title></head><body><h1>Preview</h1><ul>");
        for (String name : names) {
            html.append("<li><a href=\"").append(escape(percentEncode(name))).append("\">")
                    .append(escape(name)).append("</a></li>");
        }
        return html.append("</ul></body></html>").toString();
    }

    private Path resolvePreviewDir(RunPreviewEntity entity) {
        Path runPreviewDir = previewRunDir(entity.getWorkspaceId(), entity.getRunId());
        Path candidate = runPreviewDir.resolve(Long.toString(entity.getId()));
        if (Files.isSymbolicLink(candidate)) {
            throw new IllegalStateException("refusing symlinked preview dir: previewId=" + entity.getId());
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.getParent().equals(runPreviewDir)) {
                throw new IllegalStateException("preview dir escapes expected location: previewId="
                        + entity.getId() + ", path=" + real);
            }
            return real;
        } catch (IOException e) {
            throw new IllegalArgumentException("preview not found: runId=" + entity.getRunId()
                    + ", workspaceId=" + entity.getWorkspaceId() + ", previewId=" + entity.getId(), e);
        }
    }

    private void deletePreview(RunPreviewEntity entity) {
        Path candidate = previewRunDir(entity.getWorkspaceId(), entity.getRunId())
                .resolve(Long.toString(entity.getId()));
        try {
            if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(candidate)) {
                    throw new IllegalStateException("refusing symlinked preview dir: previewId=" + entity.getId());
                }
                Path real = candidate.toRealPath();
                if (!real.getParent().equals(previewRunDir(entity.getWorkspaceId(), entity.getRunId()))) {
                    throw new IllegalStateException("preview dir escapes expected location: previewId=" + entity.getId());
                }
                deleteTree(real);
            }
            previews.deleteById((java.io.Serializable) entity.getId());
        } catch (IOException e) {
            log.warn("preview expiry cleanup failed for {}: {}", candidate, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("preview expiry cleanup failed for {}: {}", candidate, e.getMessage());
        }
    }

    private Path previewRunDir(long workspaceId, long runId) {
        try {
            Path realRoot = Files.createDirectories(runWorkspace.root()).toRealPath();
            Path previewRoot = Files.createDirectories(realRoot.resolve(".previews")).toRealPath();
            if (!previewRoot.getParent().equals(realRoot)) {
                throw new IllegalStateException("preview root escapes run workspace root: " + previewRoot);
            }
            Path wsDir = Files.createDirectories(previewRoot.resolve(Long.toString(workspaceId))).toRealPath();
            if (!wsDir.getParent().equals(previewRoot)) {
                throw new IllegalStateException("preview workspace dir escapes root: " + wsDir);
            }
            Path runDir = Files.createDirectories(wsDir.resolve(Long.toString(runId))).toRealPath();
            if (!runDir.getParent().equals(wsDir)) {
                throw new IllegalStateException("preview run dir escapes workspace: " + runDir);
            }
            return runDir;
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare preview dirs: workspaceId=" + workspaceId
                    + ", runId=" + runId, e);
        }
    }

    private static String relativeDir(long workspaceId, long runId, long previewId) {
        return ".previews/" + workspaceId + "/" + runId + "/" + previewId;
    }

    private static void requireContained(Path realSource, Path path, long runId, long workspaceId) {
        try {
            if (!path.toRealPath().startsWith(realSource)) {
                throw new IllegalStateException("preview refuses symbolic link or escaping path: runId="
                        + runId + ", workspaceId=" + workspaceId + ", path=" + path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("preview cannot resolve path: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", path=" + path, e);
        }
    }

    private static String manifestPath(Path source, Path file) {
        return source.relativize(file).toString().replace('\\', '/');
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String percentEncode(String name) {
        StringBuilder out = new StringBuilder();
        for (byte b : name.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            int value = b & 0xff;
            if ((value >= 'a' && value <= 'z') || (value >= 'A' && value <= 'Z')
                    || (value >= '0' && value <= '9') || value == '/' || value == '.'
                    || value == '-' || value == '_' || value == '~') {
                out.append((char) value);
            } else {
                out.append('%').append(String.format("%02X", value));
            }
        }
        return out.toString();
    }

    private static void moveIntoPlace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target);
        }
    }

    private static void deleteTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (exc != null) throw exc;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteQuietly(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (Files.isSymbolicLink(root)) {
                log.warn("refusing to delete symlinked preview staging dir: {}", root);
                return;
            }
            deleteTree(root);
        } catch (IOException | RuntimeException e) {
            log.warn("preview cleanup failed for {}: {}", root, e.getMessage());
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new IllegalStateException("preview is disabled by aiworker.workflow.preview.enabled");
        }
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive: " + value);
    }

    public static class PreviewGoneException extends RuntimeException {
        public PreviewGoneException(String message) {
            super(message);
        }
    }
}
