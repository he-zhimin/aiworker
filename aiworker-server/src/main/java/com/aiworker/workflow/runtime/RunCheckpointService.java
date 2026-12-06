package com.aiworker.workflow.runtime;

import com.aiworker.workflow.repository.RunCheckpointMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Copies a run workspace into a checkpoint directory and restores it later.
 * Copy and restore both walk without following links, verify size + SHA-256
 * against the manifest, and stage into a temp directory before the final
 * atomic move so a crash never leaves a half-written checkpoint or a
 * half-restored workspace.
 */
@Service
public class RunCheckpointService {

    private static final Logger log = LoggerFactory.getLogger(RunCheckpointService.class);
    private static final String MANIFEST = "manifest.json";

    private final RunCheckpointMapper checkpoints;
    private final RunWorkspaceService runWorkspace;
    private final ObjectMapper mapper;
    private final String mode;
    private final long maxTotalBytes;
    private final long retentionHours;

    public RunCheckpointService(RunCheckpointMapper checkpoints, RunWorkspaceService runWorkspace,
                                ObjectMapper mapper,
                                @Value("${aiworker.workflow.checkpoint.mode:pause}") String mode,
                                @Value("${aiworker.workflow.checkpoint.max-total-bytes:268435456}") long maxTotalBytes,
                                @Value("${aiworker.workflow.checkpoint.retention-hours:72}") long retentionHours) {
        this.checkpoints = checkpoints;
        this.runWorkspace = runWorkspace;
        this.mapper = mapper;
        this.mode = normalizeMode(mode);
        this.maxTotalBytes = maxTotalBytes;
        this.retentionHours = retentionHours;
    }

    public String mode() {
        return mode;
    }

    public boolean checkpointOnPause() {
        return "pause".equals(mode) || "node".equals(mode);
    }

    public boolean checkpointOnNode() {
        return "node".equals(mode);
    }

    public RunCheckpointEntity create(long runId, long workspaceId, String label) {
        requirePositive(runId, "runId");
        requirePositive(workspaceId, "workspaceId");
        Path source = runWorkspace.resolveExisting(workspaceId, runId);
        Path runCheckpointDir = checkpointRunDir(workspaceId, runId);
        long id = IdWorker.getId();
        Path target = runCheckpointDir.resolve(Long.toString(id));
        Path tmp = runCheckpointDir.resolve(id + ".tmp");
        try {
            List<ManifestEntry> entries = copyInto(source, tmp, runId, workspaceId);
            byte[] manifest = mapper.writeValueAsBytes(entries);
            String manifestSha = sha256(manifest);
            Files.write(tmp.resolve(MANIFEST), manifest);
            moveIntoPlace(tmp, target);

            Instant now = Instant.now();
            RunCheckpointEntity entity = new RunCheckpointEntity();
            entity.setId(id);
            entity.setRunId(runId);
            entity.setWorkspaceId(workspaceId);
            entity.setLabel(label == null || label.isBlank() ? "manual" : label);
            entity.setState("ready");
            entity.setRelativeDir(relativeDir(workspaceId, runId, id));
            entity.setFileCount(entries.size());
            entity.setByteSize(entries.stream().mapToLong(ManifestEntry::byteSize).sum());
            entity.setManifestSha256(manifestSha);
            entity.setCreateTime(now);
            entity.setExpiresAt(retentionHours > 0 ? now.plus(Duration.ofHours(retentionHours)) : null);
            try {
                checkpoints.insert(entity);
            } catch (RuntimeException e) {
                deleteQuietly(target);
                throw new IllegalStateException("cannot persist checkpoint metadata: runId=" + runId
                        + ", workspaceId=" + workspaceId + ", checkpointId=" + id, e);
            }
            return entity;
        } catch (IOException e) {
            deleteQuietly(tmp);
            throw new IllegalStateException("cannot create checkpoint: runId=" + runId
                    + ", workspaceId=" + workspaceId, e);
        } catch (RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
    }

    public Path restore(long runId, long workspaceId, long checkpointId) {
        requirePositive(runId, "runId");
        requirePositive(workspaceId, "workspaceId");
        RunCheckpointEntity entity = checkpoints.selectById(checkpointId);
        if (entity == null || !Objects.equals(runId, entity.getRunId())
                || !Objects.equals(workspaceId, entity.getWorkspaceId())) {
            throw new IllegalArgumentException("checkpoint not found: " + checkpointId
                    + " (runId=" + runId + ", workspaceId=" + workspaceId + ")");
        }
        Path checkpointDir = resolveCheckpointDir(entity);
        List<ManifestEntry> entries = readVerifiedManifest(entity, checkpointDir);
        Path runDir = runWorkspace.ensure(workspaceId, runId);
        Path tmp = runDir.resolveSibling(runDir.getFileName() + ".restore.tmp");
        try {
            if (Files.isSymbolicLink(tmp)) {
                throw new IllegalStateException("refusing to use symlinked restore staging dir: " + tmp);
            }
            deleteTree(tmp);
            Files.createDirectories(tmp);
            for (ManifestEntry entry : entries) {
                Path source;
                try {
                    source = RunWorkspaceLayout.resolveExistingFile(checkpointDir, entry.path());
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("checkpoint entry is not a safe file: checkpointId="
                            + checkpointId + ", path=" + entry.path() + " (" + e.getMessage() + ")", e);
                }
                if (Files.size(source) != entry.byteSize() || !sha256(source).equals(entry.sha256())) {
                    throw new IllegalStateException("checkpoint entry changed since capture: checkpointId="
                            + checkpointId + ", path=" + entry.path());
                }
                Path dest = RunWorkspaceLayout.resolveContained(tmp, entry.path());
                Files.createDirectories(dest.getParent());
                Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            deleteTree(runDir);
            moveIntoPlace(tmp, runDir);
            return runDir.toRealPath();
        } catch (IOException e) {
            deleteQuietly(tmp);
            throw new IllegalStateException("cannot restore checkpoint: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", checkpointId=" + checkpointId, e);
        } catch (RuntimeException e) {
            deleteQuietly(tmp);
            throw e;
        }
    }

    public Optional<RunCheckpointEntity> latest(long runId, long workspaceId) {
        return Optional.ofNullable(checkpoints.selectOne(
                new LambdaQueryWrapper<RunCheckpointEntity>()
                        .eq(RunCheckpointEntity::getRunId, runId)
                        .eq(RunCheckpointEntity::getWorkspaceId, workspaceId)
                        .orderByDesc(RunCheckpointEntity::getCreateTime)
                        .orderByDesc(RunCheckpointEntity::getId)
                        .last("LIMIT 1")));
    }

    private List<ManifestEntry> copyInto(Path source, Path tmp, long runId, long workspaceId)
            throws IOException {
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
                    throw new IllegalStateException("checkpoint refuses symbolic link: runId=" + runId
                            + ", workspaceId=" + workspaceId + ", path=" + source.relativize(file));
                }
                if (!attrs.isRegularFile()) {
                    throw new IllegalStateException("checkpoint refuses non-regular file: runId=" + runId
                            + ", workspaceId=" + workspaceId + ", path=" + source.relativize(file));
                }
                // Windows junctions are traversed by walkFileTree but are not
                // reported as symbolic links, so verify the real path too.
                requireContained(realSource, file, runId, workspaceId);
                files.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparing(file -> manifestPath(source, file)));

        long total = 0;
        for (Path file : files) {
            total += Files.size(file);
            if (total > maxTotalBytes) {
                throw new IllegalStateException("checkpoint exceeds max total bytes: runId=" + runId
                        + ", workspaceId=" + workspaceId + ", maxBytes=" + maxTotalBytes);
            }
        }

        Files.createDirectories(tmp);
        List<ManifestEntry> entries = new ArrayList<>(files.size());
        for (Path file : files) {
            String relative = manifestPath(source, file);
            Path dest = tmp.resolve(relative);
            Files.createDirectories(dest.getParent());
            long copied = copyAndHash(file, dest);
            entries.add(new ManifestEntry(relative, copied, sha256(dest)));
        }
        return entries;
    }

    private List<ManifestEntry> readVerifiedManifest(RunCheckpointEntity entity, Path checkpointDir) {
        byte[] manifest;
        try {
            manifest = Files.readAllBytes(checkpointDir.resolve(MANIFEST));
        } catch (IOException e) {
            throw new IllegalStateException("checkpoint manifest unreadable: checkpointId=" + entity.getId(), e);
        }
        if (!sha256(manifest).equals(entity.getManifestSha256())) {
            throw new IllegalStateException("checkpoint manifest changed since capture: checkpointId="
                    + entity.getId() + ", runId=" + entity.getRunId());
        }
        try {
            return mapper.readValue(manifest, new TypeReference<List<ManifestEntry>>() {});
        } catch (IOException e) {
            throw new IllegalStateException("checkpoint manifest malformed: checkpointId=" + entity.getId(), e);
        }
    }

    private Path resolveCheckpointDir(RunCheckpointEntity entity) {
        Path runCheckpointDir = checkpointRunDir(entity.getWorkspaceId(), entity.getRunId());
        Path candidate = runCheckpointDir.resolve(Long.toString(entity.getId()));
        if (Files.isSymbolicLink(candidate)) {
            throw new IllegalStateException("refusing symlinked checkpoint dir: checkpointId=" + entity.getId());
        }
        try {
            Path real = candidate.toRealPath();
            if (!real.getParent().equals(runCheckpointDir)) {
                throw new IllegalStateException("checkpoint dir escapes expected location: checkpointId="
                        + entity.getId() + ", path=" + real);
            }
            return real;
        } catch (IOException e) {
            throw new IllegalStateException("checkpoint dir missing: checkpointId=" + entity.getId(), e);
        }
    }

    private Path checkpointRunDir(long workspaceId, long runId) {
        try {
            Path realRoot = Files.createDirectories(runWorkspace.root()).toRealPath();
            Path cpRoot = Files.createDirectories(realRoot.resolve(".checkpoints")).toRealPath();
            if (!cpRoot.getParent().equals(realRoot)) {
                throw new IllegalStateException("checkpoint root escapes run workspace root: " + cpRoot);
            }
            Path wsDir = Files.createDirectories(cpRoot.resolve(Long.toString(workspaceId))).toRealPath();
            if (!wsDir.getParent().equals(cpRoot)) {
                throw new IllegalStateException("checkpoint workspace dir escapes root: " + wsDir);
            }
            Path runDir = Files.createDirectories(wsDir.resolve(Long.toString(runId))).toRealPath();
            if (!runDir.getParent().equals(wsDir)) {
                throw new IllegalStateException("checkpoint run dir escapes workspace: " + runDir);
            }
            return runDir;
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare checkpoint dirs: workspaceId=" + workspaceId
                    + ", runId=" + runId, e);
        }
    }

    private static String relativeDir(long workspaceId, long runId, long checkpointId) {
        return ".checkpoints/" + workspaceId + "/" + runId + "/" + checkpointId;
    }

    private static void requireContained(Path realSource, Path path, long runId, long workspaceId) {
        try {
            if (!path.toRealPath().startsWith(realSource)) {
                throw new IllegalStateException("checkpoint refuses symbolic link or escaping path: runId="
                        + runId + ", workspaceId=" + workspaceId + ", path=" + path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("checkpoint cannot resolve path: runId=" + runId
                    + ", workspaceId=" + workspaceId + ", path=" + path, e);
        }
    }

    private static String manifestPath(Path source, Path file) {
        return source.relativize(file).toString().replace('\\', '/');
    }

    private static long copyAndHash(Path source, Path dest) throws IOException {
        MessageDigest digest = newDigest();
        long total = 0;
        try (InputStream in = Files.newInputStream(source); OutputStream out = Files.newOutputStream(dest)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
                total += read;
            }
        }
        return total;
    }

    private static void moveIntoPlace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target);
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        if (Files.isSymbolicLink(root)) {
            throw new IllegalStateException("refusing to delete symlinked path: " + root);
        }
        try {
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
        } catch (IOException e) {
            throw new IllegalStateException("cannot delete checkpoint staging dir: " + root, e);
        }
    }

    private static void deleteQuietly(Path root) {
        try {
            deleteTree(root);
        } catch (RuntimeException e) {
            log.warn("checkpoint cleanup failed for {}: {}", root, e.getMessage());
        }
    }

    private static String normalizeMode(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase();
        if ("off".equals(value) || "pause".equals(value) || "node".equals(value)) {
            return value;
        }
        log.warn("unknown aiworker.workflow.checkpoint.mode='{}', falling back to 'pause'", raw);
        return "pause";
    }

    private static void requirePositive(long value, String name) {
        if (value <= 0) throw new IllegalArgumentException(name + " must be positive: " + value);
    }

    private static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(newDigest().digest(bytes));
    }

    private static String sha256(Path file) {
        MessageDigest digest = newDigest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot hash checkpoint file: " + file, e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record ManifestEntry(String path, long byteSize, String sha256) {
    }
}
