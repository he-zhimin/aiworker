package com.aiworker.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceQuotaMonitorTest {
    @TempDir Path workspace;

    @Test
    void detectsWorkspaceOverQuotaAndInvokesStop() throws Exception {
        Files.write(workspace.resolve("large.bin"), new byte[11]);
        AtomicBoolean stopped = new AtomicBoolean();

        try (WorkspaceQuotaMonitor monitor = new WorkspaceQuotaMonitor(
                workspace, 10, () -> stopped.set(true))) {
            monitor.check();

            assertTrue(monitor.isExceeded());
            assertTrue(stopped.get());
            assertEquals(11, monitor.observedBytes());
            assertTrue(monitor.failure().getMessage().contains("11"));
            assertTrue(monitor.failure().getMessage().contains("10"));
        }
    }

    @Test
    void toleratesFilesRemovedDuringScanButNotOtherIoFailures() throws Exception {
        Path missing = workspace.resolve("removed.txt");
        assertEquals(FileVisitResult.CONTINUE,
                WorkspaceQuotaMonitor.visitFailure(missing, new NoSuchFileException(missing.toString()), workspace));
        assertThrows(IOException.class, () -> WorkspaceQuotaMonitor.visitFailure(
                workspace, new NoSuchFileException("root removed"), workspace));
        assertThrows(IOException.class, () -> WorkspaceQuotaMonitor.visitFailure(
                workspace.resolve("denied.txt"), new IOException("permission denied"), workspace));
    }

    @Test
    void allowsWorkspaceWithinQuota() throws Exception {
        Files.write(workspace.resolve("small.bin"), new byte[10]);
        AtomicBoolean stopped = new AtomicBoolean();

        try (WorkspaceQuotaMonitor monitor = new WorkspaceQuotaMonitor(
                workspace, 10, () -> stopped.set(true))) {
            monitor.check();

            assertFalse(monitor.isExceeded());
            assertFalse(stopped.get());
            assertEquals(10, monitor.observedBytes());
        }
    }
}
