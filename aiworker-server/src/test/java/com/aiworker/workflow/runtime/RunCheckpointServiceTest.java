package com.aiworker.workflow.runtime;

import com.aiworker.workflow.repository.RunCheckpointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RunCheckpointServiceTest {

    @TempDir Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();
    private final RunCheckpointMapper checkpoints = mock(RunCheckpointMapper.class);
    private RunWorkspaceService runWorkspace;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        runWorkspace = new RunWorkspaceService(tempDir.toString(), true);
    }

    private RunCheckpointService service(long maxBytes, long retentionHours) {
        return new RunCheckpointService(checkpoints, runWorkspace, mapper, "pause", maxBytes, retentionHours);
    }

    @AfterEach
    void tearDown() throws IOException {
        if (Files.exists(tempDir)) {
            try (var paths = Files.walk(tempDir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // best-effort
                    }
                });
            }
        }
    }

    @Test
    void createCopiesTreeAndWritesManifest() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.writeString(workspace.resolve("a.txt"), "hello");
        Files.createDirectories(workspace.resolve("nested"));
        Files.writeString(workspace.resolve("nested/b.txt"), "world!");

        RunCheckpointEntity entity = service(1_000_000L, 72).create(77L, 9L, "manual");

        assertEquals("ready", entity.getState());
        assertEquals(2, entity.getFileCount());
        assertEquals(11L, entity.getByteSize());
        assertEquals(64, entity.getManifestSha256().length());
        assertNotNull(entity.getExpiresAt());
        verify(checkpoints).insert(entity);

        Path checkpointDir = tempDir.resolve(entity.getRelativeDir());
        assertTrue(Files.isDirectory(checkpointDir));
        assertEquals("hello", Files.readString(checkpointDir.resolve("a.txt")));
        assertEquals("world!", Files.readString(checkpointDir.resolve("nested/b.txt")));

        JsonNode manifest = mapper.readTree(checkpointDir.resolve("manifest.json").toFile());
        assertEquals(2, manifest.size());
        assertEquals("a.txt", manifest.get(0).get("path").asText());
        assertEquals("nested/b.txt", manifest.get(1).get("path").asText());
        assertEquals(5, manifest.get(0).get("byteSize").asLong());
    }

    @Test
    void restoreReplacesWorkspaceWithCheckpointContent() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.writeString(workspace.resolve("a.txt"), "hello");
        Files.createDirectories(workspace.resolve("nested"));
        Files.writeString(workspace.resolve("nested/b.txt"), "world!");
        RunCheckpointEntity entity = service(1_000_000L, 72).create(77L, 9L, "manual");
        when(checkpoints.selectById(entity.getId())).thenReturn(entity);

        Files.writeString(workspace.resolve("a.txt"), "tampered");
        Files.delete(workspace.resolve("nested/b.txt"));
        Files.writeString(workspace.resolve("extra.txt"), "late");

        Path restored = service(1_000_000L, 72).restore(77L, 9L, entity.getId());

        assertEquals("hello", Files.readString(restored.resolve("a.txt")));
        assertEquals("world!", Files.readString(restored.resolve("nested/b.txt")));
        assertFalse(Files.exists(restored.resolve("extra.txt")));
        assertFalse(Files.exists(restored.resolveSibling(restored.getFileName() + ".restore.tmp")));
    }

    @Test
    void restoreRejectsCheckpointFromAnotherWorkspace() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.writeString(workspace.resolve("a.txt"), "hello");
        RunCheckpointEntity entity = service(1_000_000L, 72).create(77L, 9L, "manual");
        when(checkpoints.selectById(entity.getId())).thenReturn(entity);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service(1_000_000L, 72).restore(77L, 10L, entity.getId()));

        assertTrue(error.getMessage().contains("checkpoint not found"));
        assertTrue(error.getMessage().contains("77"));
        assertTrue(error.getMessage().contains("10"));
    }

    @Test
    void createRejectsSymlinksWithoutFollowingThem() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Path outside = Files.createDirectories(tempDir.resolveSibling("outside-" + System.nanoTime()));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        try {
            Files.createSymbolicLink(workspace.resolve("link"), outside);
        } catch (Exception e) {
            if (!System.getProperty("os.name").startsWith("Windows")) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false,
                        "symlink not permitted: " + e.getMessage());
            }
            Process junction = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                    workspace.resolve("link").toString(), outside.toString()).inheritIO().start();
            org.junit.jupiter.api.Assumptions.assumeTrue(junction.waitFor() == 0,
                    "directory junction unavailable");
        }

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service(1_000_000L, 72).create(77L, 9L, "manual"));

        assertTrue(error.getMessage().contains("symbolic link"));
        assertTrue(error.getMessage().contains("77"));
        verify(checkpoints, never()).insert(any(RunCheckpointEntity.class));
    }

    @Test
    void createRejectsWhenTotalBytesExceedLimit() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.writeString(workspace.resolve("big.txt"), "12345");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service(4L, 72).create(77L, 9L, "manual"));

        assertTrue(error.getMessage().contains("checkpoint exceeds max total bytes"));
        assertTrue(error.getMessage().contains("4"));
        verify(checkpoints, never()).insert(any(RunCheckpointEntity.class));
    }

    @Test
    void restoreRejectsTamperedCheckpointManifest() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.writeString(workspace.resolve("a.txt"), "hello");
        RunCheckpointEntity entity = service(1_000_000L, 72).create(77L, 9L, "manual");
        when(checkpoints.selectById(entity.getId())).thenReturn(entity);
        Files.writeString(tempDir.resolve(entity.getRelativeDir()).resolve("manifest.json"), "[]");

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> service(1_000_000L, 72).restore(77L, 9L, entity.getId()));

        assertTrue(error.getMessage().contains("manifest"));
        assertTrue(error.getMessage().contains(Long.toString(entity.getId())));
    }

    @Test
    void latestReturnsTheNewestCheckpointForTheRun() {
        RunCheckpointEntity entity = new RunCheckpointEntity();
        entity.setId(5L);
        when(checkpoints.selectOne(any())).thenReturn(entity);

        assertEquals(entity, service(1_000_000L, 72).latest(77L, 9L).orElseThrow());
    }
}
