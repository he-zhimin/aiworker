package com.aiworker.workflow.artifact;

import com.aiworker.workflow.model.WorkflowRunArtifactEntity;
import com.aiworker.workflow.repository.WorkflowRunArtifactMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RunArtifactServiceTest {
    @TempDir Path runWorkspace;

    @Test
    void collectsSha256AndSizeForDeclaredFiles() throws Exception {
        Files.writeString(runWorkspace.resolve("report.md"), "hello");
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("report.md", "text/markdown", true)));
        RunArtifactService service = new RunArtifactService(null);

        var collected = service.validateAndDescribe(runWorkspace, contract);

        assertEquals(1, collected.size());
        assertEquals("report.md", collected.get(0).relativePath());
        assertEquals(5L, collected.get(0).byteSize());
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                collected.get(0).sha256());
    }

    @Test
    void missingRequiredFileFailsClosed() {
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("missing.json", "application/json", true)));
        RunArtifactService service = new RunArtifactService(null);
        ArtifactViolationException error = assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, contract));
        assertTrue(error.getMessage().contains("artifact_missing:missing.json"));
    }

    @Test
    void pathTraversalAndAbsolutePathsAreRejected() throws Exception {
        ArtifactContract traversal = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("../escape.txt", "text/plain", true)));
        RunArtifactService service = new RunArtifactService(null);
        assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, traversal));
        ArtifactContract absolute = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec(runWorkspace.resolve("x.txt").toString(), "text/plain", true)));
        assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, absolute));
    }

    @Test
    void oversizedFileFailsClosed() throws Exception {
        Files.write(runWorkspace.resolve("big.bin"), new byte[1025]);
        ArtifactContract contract = new ArtifactContract("text", List.of(), 1024L,
                List.of(new ArtifactFileSpec("big.bin", "application/octet-stream", true)));
        RunArtifactService service = new RunArtifactService(null);
        ArtifactViolationException error = assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, contract));
        assertTrue(error.getMessage().contains("artifact_too_large:big.bin"));
    }

    @Test
    void symlinkedArtifactPathIsRejected() throws Exception {
        Path outside = Files.createTempDirectory("artifact-outside-");
        Files.writeString(outside.resolve("secret.txt"), "outside");
        Path link = runWorkspace.resolve("linked");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (Exception e) {
            if (!System.getProperty("os.name").startsWith("Windows")) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "symlink not permitted: " + e.getMessage());
            }
            Process junction = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                    link.toString(), outside.toString()).inheritIO().start();
            org.junit.jupiter.api.Assumptions.assumeTrue(junction.waitFor() == 0, "directory junction unavailable");
        }
        ArtifactContract contract = new ArtifactContract("text", List.of(), 1024L,
                List.of(new ArtifactFileSpec("linked/secret.txt", "text/plain", true)));
        RunArtifactService service = new RunArtifactService(null);
        assertThrows(ArtifactViolationException.class,
                () -> service.validateAndDescribe(runWorkspace, contract));
    }

    @Test
    void optionalMissingFileIsSkipped() {
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("optional.txt", "text/plain", false)));
        RunArtifactService service = new RunArtifactService(null);
        assertTrue(service.validateAndDescribe(runWorkspace, contract).isEmpty());
    }

    @Test
    void collectPersistsDeclaredFilesAndSkipsDuplicates() throws Exception {
        Files.writeString(runWorkspace.resolve("report.md"), "hello");
        ArtifactContract contract = new ArtifactContract("json", List.of(), 1024L,
                List.of(new ArtifactFileSpec("report.md", "text/markdown", true)));
        WorkflowRunArtifactMapper mapper = mock(WorkflowRunArtifactMapper.class);
        when(mapper.selectOne(any())).thenReturn(null);
        RunArtifactService service = new RunArtifactService(mapper);

        List<WorkflowRunArtifactEntity> first = service.collect(5L, 9L, "review", 2, 1, runWorkspace, contract);

        assertEquals(1, first.size());
        verify(mapper, times(1)).insert(any(WorkflowRunArtifactEntity.class));
        WorkflowRunArtifactEntity saved = first.get(0);
        assertEquals(5L, saved.getRunId());
        assertEquals(9L, saved.getWorkspaceId());
        assertEquals("review", saved.getNodeName());
        assertEquals(2, saved.getAttemptNo());
        assertEquals(1, saved.getReworkNo());
        assertEquals("report.md", saved.getRelativePath());
        assertEquals(5L, saved.getByteSize());
        assertTrue(saved.getRequired());
        assertNotNull(saved.getCreateTime());

        WorkflowRunArtifactEntity existing = new WorkflowRunArtifactEntity();
        existing.setId(40L);
        when(mapper.selectOne(any())).thenReturn(existing);
        List<WorkflowRunArtifactEntity> second = service.collect(5L, 9L, "review", 2, 1, runWorkspace, contract);
        assertEquals(40L, second.get(0).getId());
        verify(mapper, times(1)).insert(any(WorkflowRunArtifactEntity.class));
    }
}
