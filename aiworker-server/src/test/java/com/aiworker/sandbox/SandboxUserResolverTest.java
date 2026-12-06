package com.aiworker.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class SandboxUserResolverTest {
    @TempDir Path workspace;

    private final SandboxUserResolver resolver = new SandboxUserResolver();

    @Test
    void explicitUserWins() {
        assertEquals("1234:5678", resolver.resolve(workspace, "1234:5678"));
    }

    @Test
    void autoResolvesToNumericUserOrFallback() {
        assertTrue(resolver.resolve(workspace, "auto").matches("\\d+:\\d+"));
        assertEquals("10001:10001", resolver.resolve(workspace, ""));
    }

    @Test
    void autoNeverSelectsContainerRoot() {
        try (MockedStatic<Files> files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
            files.when(() -> Files.readAttributes(
                    workspace, "unix:*", LinkOption.NOFOLLOW_LINKS))
                    .thenReturn(Map.of("uid", 0, "gid", 0));

            assertEquals("10001:10001", resolver.resolve(workspace, "auto"));
        }
    }

    @Test
    void explicitRootIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(workspace, "0:0"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(workspace, "root"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(workspace, "000:000"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(workspace, "0000"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(workspace, "+0:10001"));
    }
}
