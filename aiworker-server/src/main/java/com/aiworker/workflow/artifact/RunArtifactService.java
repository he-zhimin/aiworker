package com.aiworker.workflow.artifact;

import com.aiworker.workflow.model.WorkflowRunArtifactEntity;
import com.aiworker.workflow.repository.WorkflowRunArtifactMapper;
import com.aiworker.workflow.runtime.RunWorkspaceLayout;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

@Service
public class RunArtifactService {

    private final WorkflowRunArtifactMapper artifacts;

    public RunArtifactService(WorkflowRunArtifactMapper artifacts) {
        this.artifacts = artifacts;
    }

    public List<ArtifactDescriptor> validateAndDescribe(Path runWorkspace, ArtifactContract contract) {
        if (contract == null || contract.files().isEmpty()) {
            return List.of();
        }
        Path root;
        try {
            root = runWorkspace.toRealPath();
        } catch (IOException e) {
            throw new ArtifactViolationException("run workspace unreadable: " + runWorkspace, e);
        }
        List<ArtifactDescriptor> descriptors = new ArrayList<>();
        for (ArtifactFileSpec spec : contract.files()) {
            if (spec == null) {
                throw new ArtifactViolationException("artifact_path_invalid:null");
            }
            Path candidate;
            try {
                candidate = RunWorkspaceLayout.resolveContained(root, spec.path());
            } catch (IllegalArgumentException e) {
                throw new ArtifactViolationException("artifact_invalid_path:" + spec.path()
                        + " (" + e.getMessage() + ")", e);
            }
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                if (spec.required()) {
                    throw new ArtifactViolationException("artifact_missing:" + spec.path());
                }
                continue;
            }
            Path real;
            try {
                real = RunWorkspaceLayout.resolveExistingFile(root, spec.path());
            } catch (IllegalArgumentException e) {
                throw new ArtifactViolationException("artifact_invalid_path:" + spec.path()
                        + " (" + e.getMessage() + ")", e);
            }
            long byteSize;
            String sha256;
            try {
                byteSize = Files.size(real);
                if (byteSize > contract.maxBytes()) {
                    throw new ArtifactViolationException("artifact_too_large:" + spec.path()
                            + " (bytes=" + byteSize + ", maxBytes=" + contract.maxBytes() + ")");
                }
                sha256 = sha256(real);
            } catch (IOException e) {
                throw new ArtifactViolationException("artifact_unreadable:" + spec.path(), e);
            }
            descriptors.add(new ArtifactDescriptor(spec.path(),
                    mediaTypeOf(spec), byteSize, sha256, spec.required()));
        }
        return descriptors;
    }

    public List<WorkflowRunArtifactEntity> collect(long runId, long workspaceId, String nodeName,
                                                   int attemptNo, int reworkNo, Path runWorkspace,
                                                   ArtifactContract contract) {
        if (artifacts == null) {
            throw new IllegalStateException("artifact mapper is not configured");
        }
        List<WorkflowRunArtifactEntity> result = new ArrayList<>();
        for (ArtifactDescriptor descriptor : validateAndDescribe(runWorkspace, contract)) {
            WorkflowRunArtifactEntity existing = artifacts.selectOne(new LambdaQueryWrapper<WorkflowRunArtifactEntity>()
                    .eq(WorkflowRunArtifactEntity::getRunId, runId)
                    .eq(WorkflowRunArtifactEntity::getWorkspaceId, workspaceId)
                    .eq(WorkflowRunArtifactEntity::getNodeName, nodeName)
                    .eq(WorkflowRunArtifactEntity::getAttemptNo, attemptNo)
                    .eq(WorkflowRunArtifactEntity::getReworkNo, reworkNo)
                    .eq(WorkflowRunArtifactEntity::getRelativePath, descriptor.relativePath()));
            if (existing != null) {
                result.add(existing);
                continue;
            }
            WorkflowRunArtifactEntity entity = new WorkflowRunArtifactEntity();
            entity.setRunId(runId);
            entity.setWorkspaceId(workspaceId);
            entity.setNodeName(nodeName);
            entity.setAttemptNo(attemptNo);
            entity.setReworkNo(reworkNo);
            entity.setRelativePath(descriptor.relativePath());
            entity.setMediaType(descriptor.mediaType());
            entity.setByteSize(descriptor.byteSize());
            entity.setSha256(descriptor.sha256());
            entity.setRequired(descriptor.required());
            entity.setCreateTime(Instant.now());
            artifacts.insert(entity);
            result.add(entity);
        }
        return result;
    }

    public List<WorkflowRunArtifactEntity> list(long runId, long workspaceId) {
        return artifacts.selectList(new LambdaQueryWrapper<WorkflowRunArtifactEntity>()
                .eq(WorkflowRunArtifactEntity::getRunId, runId)
                .eq(WorkflowRunArtifactEntity::getWorkspaceId, workspaceId)
                .orderByAsc(WorkflowRunArtifactEntity::getId));
    }

    /** Returns null unless the artifact row belongs to both the run and the workspace. */
    public WorkflowRunArtifactEntity get(long artifactId, long runId, long workspaceId) {
        return artifacts.selectOne(new LambdaQueryWrapper<WorkflowRunArtifactEntity>()
                .eq(WorkflowRunArtifactEntity::getId, artifactId)
                .eq(WorkflowRunArtifactEntity::getRunId, runId)
                .eq(WorkflowRunArtifactEntity::getWorkspaceId, workspaceId));
    }

    /** Re-hashes the file and compares size + digest against the captured manifest. */
    public boolean matchesManifest(Path file, long byteSize, String sha256) {
        try {
            return Files.size(file) == byteSize && sha256(file).equals(sha256);
        } catch (IOException e) {
            return false;
        }
    }

    private static String mediaTypeOf(ArtifactFileSpec spec) {
        if (spec.contentType() != null && !spec.contentType().isBlank()) {
            return spec.contentType();
        }
        return ArtifactFileSpec.inferContentType(spec.path());
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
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

    public record ArtifactDescriptor(String relativePath, String mediaType, long byteSize,
                                     String sha256, boolean required) {
    }
}
