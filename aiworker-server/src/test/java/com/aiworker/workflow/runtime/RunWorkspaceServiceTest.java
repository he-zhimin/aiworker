package com.aiworker.workflow.runtime;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RunWorkspaceServiceTest {
    @TempDir Path root;

    @Test
    void ensureCreatesWorkspaceScopedRunDirectoryIdempotently() throws Exception {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        Path first = service.ensure(9L, 77L);
        Path second = service.ensure(9L, 77L);
        assertEquals(first, second);
        assertTrue(Files.isDirectory(first));
        assertEquals(root.toRealPath().resolve("9").resolve("77"), first);
    }

    @Test
    void nonPositiveIdsAreRejected() {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        assertThrows(IllegalArgumentException.class, () -> service.ensure(0L, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.ensure(1L, 0L));
    }

    @Test
    void disabledWorkspaceFailsClosed() {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), false);
        assertThrows(IllegalStateException.class, () -> service.ensure(1L, 2L));
    }

    @Test
    void deleteRemovesOnlyTheRequestedRun() throws Exception {
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        Path keep = service.ensure(9L, 1L);
        Path remove = service.ensure(9L, 2L);
        Files.writeString(keep.resolve("keep.txt"), "keep");
        Files.writeString(remove.resolve("drop.txt"), "drop");

        service.delete(9L, 2L);

        assertTrue(Files.exists(keep.resolve("keep.txt")));
        assertFalse(Files.exists(remove));
        service.delete(9L, 2L); // idempotent
    }

    @Test
    void symlinkedRunDirectoryIsRejected() throws Exception {
        Path outside = Files.createDirectories(root.getParent().resolve("outside-" + System.nanoTime()));
        Path wsDir = Files.createDirectories(root.resolve("9"));
        try {
            Files.createSymbolicLink(wsDir.resolve("77"), outside);
        } catch (Exception e) {
            if (!System.getProperty("os.name").startsWith("Windows")) {
                Assumptions.assumeTrue(false, "symlink not permitted: " + e.getMessage());
            }
            Process junction = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                    wsDir.resolve("77").toString(), outside.toString()).inheritIO().start();
            Assumptions.assumeTrue(junction.waitFor() == 0, "directory junction unavailable");
        }
        RunWorkspaceService service = new RunWorkspaceService(root.toString(), true);
        assertThrows(IllegalStateException.class, () -> service.ensure(9L, 77L));
    }
}
