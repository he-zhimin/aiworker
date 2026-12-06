package com.aiworker.workflow.runtime;

import com.aiworker.workflow.repository.RunPreviewMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunPreviewServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir Path tempDir;

    private final RunPreviewMapper previews = mock(RunPreviewMapper.class);
    private RunWorkspaceService runWorkspace;

    @BeforeEach
    void setUp() {
        runWorkspace = new RunWorkspaceService(tempDir.resolve("runs").toString(), true);
    }

    @Test
    void publishCopiesOnlyTheDeclaredDirectory() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 77L);
        Files.createDirectories(workspace.resolve("dist/assets"));
        Files.writeString(workspace.resolve("dist/index.html"), "<h1>hi</h1>");
        Files.writeString(workspace.resolve("dist/assets/app.css"), "body{}");
        Files.writeString(workspace.resolve("secret.txt"), "nope");

        RunPreviewEntity entity = service(true).publish(77L, 9L, "dist");

        assertEquals("ready", entity.getState());
        assertEquals("dist", entity.getSourceRelativeDir());
        assertEquals(2, entity.getFileCount());
        assertEquals("<h1>hi</h1>", Files.readString(previewDir(entity).resolve("index.html")));
        assertTrue(Files.exists(previewDir(entity).resolve("assets/app.css")));
        assertFalse(Files.exists(previewDir(entity).resolve("secret.txt")));
        assertTrue(entity.getExpiresAt().isAfter(NOW));
        verify(previews).insert(any(RunPreviewEntity.class));
    }

    @Test
    void missingIndexGeneratesDirectoryListing() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 78L);
        Files.createDirectories(workspace.resolve("site"));
        Files.writeString(workspace.resolve("site/page.txt"), "page");

        RunPreviewEntity entity = service(true).publish(78L, 9L, "site");

        String index = Files.readString(previewDir(entity).resolve("index.html"));
        assertTrue(index.contains("page.txt"));
        assertTrue(index.contains("<!doctype html>"));
    }

    @Test
    void expiredPreviewReturnsGone() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 79L);
        Files.writeString(workspace.resolve("index.html"), "<h1>x</h1>");
        RunPreviewEntity entity = service(true).publish(79L, 9L, "");
        when(previews.selectOne(any())).thenReturn(entity);

        RunPreviewService.PreviewGoneException error = assertThrows(
                RunPreviewService.PreviewGoneException.class,
                () -> serviceAt(NOW.plusSeconds(25 * 3600)).resolve(79L, 9L, "index.html"));

        assertTrue(error.getMessage().contains("expired"));
        assertFalse(Files.exists(previewDir(entity)));
    }

    @Test
    void crossWorkspacePreviewIsNotFound() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 80L);
        Files.writeString(workspace.resolve("index.html"), "<h1>x</h1>");
        RunPreviewEntity entity = service(true).publish(80L, 9L, "");
        when(previews.selectOne(any())).thenReturn(entity);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service(true).resolve(80L, 100L, "index.html"));

        assertTrue(error.getMessage().contains("preview not found"));
    }

    @Test
    void dotDotAndAbsolutePathsAreRejected() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 81L);
        Files.writeString(workspace.resolve("index.html"), "<h1>x</h1>");
        RunPreviewEntity entity = service(true).publish(81L, 9L, "");
        when(previews.selectOne(any())).thenReturn(entity);

        assertThrows(IllegalArgumentException.class,
                () -> service(true).resolve(81L, 9L, "../outside.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> service(true).resolve(81L, 9L, "/etc/passwd"));
        assertThrows(IllegalArgumentException.class,
                () -> service(true).resolve(81L, 9L, "assets/../../escape.txt"));
    }

    @Test
    void disabledPreviewFailsClosed() throws Exception {
        Path workspace = runWorkspace.ensure(9L, 82L);
        Files.writeString(workspace.resolve("index.html"), "<h1>x</h1>");
        RunPreviewService disabled = service(false);

        assertThrows(IllegalStateException.class, () -> disabled.publish(82L, 9L, ""));
        assertThrows(IllegalStateException.class, () -> disabled.resolve(82L, 9L, "index.html"));
    }

    private RunPreviewService service(boolean enabled) {
        return new RunPreviewService(previews, runWorkspace, enabled, 24, 134217728, CLOCK);
    }

    private RunPreviewService serviceAt(Instant instant) {
        return new RunPreviewService(previews, runWorkspace, true, 24, 134217728,
                Clock.fixed(instant, ZoneOffset.UTC));
    }

    private Path previewDir(RunPreviewEntity entity) {
        return tempDir.resolve("runs/.previews/9/" + entity.getRunId() + "/" + entity.getId());
    }
}
