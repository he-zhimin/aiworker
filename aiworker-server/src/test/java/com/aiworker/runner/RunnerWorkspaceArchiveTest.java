package com.aiworker.runner;

import com.aiworker.workflow.runtime.RunWorkspaceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunnerWorkspaceArchiveTest {

    @TempDir Path root;

    private RunnerWorkspaceArchive archive(long maxBytes) {
        return new RunnerWorkspaceArchive(new RunWorkspaceService(root.toString(), true), maxBytes);
    }

    @Test
    void roundTripReplacesTheRunWorkspace() throws Exception {
        RunWorkspaceService workspaces = new RunWorkspaceService(root.toString(), true);
        Path run = workspaces.ensure(7, 11);
        Files.writeString(run.resolve("a.txt"), "first");
        Files.createDirectories(run.resolve("src"));
        Files.writeString(run.resolve("src/app.js"), "console.log(1)");

        byte[] zip = archive(1_000_000).export(7, 11);
        Files.writeString(run.resolve("stale.txt"), "should disappear");

        archive(1_000_000).importArchive(7, 11, new ByteArrayInputStream(zip));

        assertTrue(Files.exists(run.resolve("a.txt")));
        assertEquals("console.log(1)", Files.readString(run.resolve("src/app.js")));
        assertFalse(Files.exists(run.resolve("stale.txt")));
    }

    @Test
    void oversizedWorkspaceIsRejectedWithActualBytes() throws Exception {
        Path run = new RunWorkspaceService(root.toString(), true).ensure(7, 11);
        Files.write(run.resolve("big.bin"), new byte[128]);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> archive(64).export(7, 11));

        assertTrue(ex.getMessage().contains("runId=11"), ex.getMessage());
        assertTrue(ex.getMessage().contains("maxBytes=64"), ex.getMessage());
    }

    @Test
    void zipSlipEntryIsRejectedAndOriginalWorkspaceSurvives() throws Exception {
        RunWorkspaceService workspaces = new RunWorkspaceService(root.toString(), true);
        Path run = workspaces.ensure(7, 11);
        Files.writeString(run.resolve("keep.txt"), "keep");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("../evil.txt"));
            zip.write("pwned".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> archive(1_000_000).importArchive(7, 11, new ByteArrayInputStream(out.toByteArray())));

        assertTrue(ex.getMessage().contains("runId=11"), ex.getMessage());
        assertTrue(ex.getMessage().contains("../evil.txt"), ex.getMessage());
        assertEquals("keep", Files.readString(run.resolve("keep.txt")));
        assertFalse(Files.exists(root.resolve("7").resolve("evil.txt")));
    }

    @Test
    void corruptArchiveKeepsTheOriginalWorkspace() throws Exception {
        RunWorkspaceService workspaces = new RunWorkspaceService(root.toString(), true);
        Path run = workspaces.ensure(7, 11);
        Files.writeString(run.resolve("keep.txt"), "keep");

        assertThrows(RuntimeException.class, () -> archive(1_000_000)
                .importArchive(7, 11, new ByteArrayInputStream("not-a-zip".getBytes(StandardCharsets.UTF_8))));

        assertEquals("keep", Files.readString(run.resolve("keep.txt")));
    }

    @Test
    void exportedBytesAreAValidZip() throws Exception {
        Path run = new RunWorkspaceService(root.toString(), true).ensure(7, 11);
        Files.writeString(run.resolve("hello.txt"), "hello");

        byte[] bytes = archive(1_000_000).export(7, 11);
        byte[] read = new byte[2];
        System.arraycopy(bytes, 0, read, 0, 2);

        assertArrayEquals(new byte[]{'P', 'K'}, read);
    }
}
