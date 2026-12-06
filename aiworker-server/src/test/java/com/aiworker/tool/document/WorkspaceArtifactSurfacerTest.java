package com.aiworker.tool.document;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Files a tool run writes to the working dir should surface as one-click
 * downloads (issue #191): registered in the generated-file cache and returned as
 * {@code [name](url)} links the chat layer scans for. Pre-existing, scratch, and
 * hidden files are excluded.
 */
class WorkspaceArtifactSurfacerTest {

    private static final Pattern LINK = Pattern.compile(
            "\\[([^\\]]+)\\]\\(((?:https?://[^/\\s)\\]]+)?/api/v1/files/generated/[A-Za-z0-9-]+)\\)");

    private Path tmp;
    private Path cacheDir;

    @AfterEach
    void cleanup() throws Exception {
        for (Path root : new Path[]{tmp, cacheDir}) {
            if (root != null && Files.exists(root)) {
                try (var s = Files.walk(root)) {
                    s.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignore) { }
                    });
                }
            }
        }
    }

    @Test
    @DisplayName("Files written during the run surface as links; old/noise files do not")
    void surfacesNewlyWrittenFiles() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win"),
                "Artifact reads require SecureDirectoryStream");
        tmp = Files.createTempDirectory("artifacts-");
        cacheDir = Files.createTempDirectory("cache-");
        GeneratedFileCache cache = new GeneratedFileCache(cacheDir);

        Path old = Files.write(tmp.resolve("old.txt"), "old".getBytes());
        Files.setLastModifiedTime(old, FileTime.fromMillis(1_000L));

        long runStart = System.currentTimeMillis();
        Thread.sleep(5);

        Files.write(tmp.resolve("report.xlsx"), "PK fake-xlsx".getBytes());
        Files.write(tmp.resolve("data.csv"), "a,b\n1,2\n".getBytes());
        Files.write(tmp.resolve("scratch.tmp"), "x".getBytes());
        Files.write(tmp.resolve(".hidden"), "x".getBytes());

        List<String> links = WorkspaceArtifactSurfacer.collect(cache, tmp, runStart, null);

        assertEquals(2, links.size(), "expected the two real artifacts, got: " + links);
        assertTrue(links.stream().anyMatch(l -> l.contains("report.xlsx")));
        assertTrue(links.stream().anyMatch(l -> l.contains("data.csv")));
        assertFalse(links.stream().anyMatch(l -> l.contains("old.txt")), "pre-existing file must not surface");
        assertFalse(links.stream().anyMatch(l -> l.contains(".tmp")), ".tmp must not surface");
        assertFalse(links.stream().anyMatch(l -> l.contains(".hidden")), "hidden file must not surface");

        for (String link : links) {
            Matcher m = LINK.matcher(link);
            assertTrue(m.matches(), "link not in extractable form: " + link);
            String id = m.group(2).substring(m.group(2).lastIndexOf('/') + 1);
            Optional<GeneratedFileCache.Entry> entry = cache.get(id);
            assertTrue(entry.isPresent(), "cached artifact must be retrievable: " + link);
        }
    }

    @Test
    void doesNotSurfaceSymbolicLinksToHostFiles() throws Exception {
        tmp = Files.createTempDirectory("artifacts-");
        cacheDir = Files.createTempDirectory("cache-");
        Path outside = Files.writeString(Files.createTempDirectory("host-secret-").resolve("secret.txt"), "secret");
        try {
            Files.createSymbolicLink(tmp.resolve("leaked.txt"), outside);
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "Symbolic links unavailable: " + e.getMessage());
        }

        List<String> links = WorkspaceArtifactSurfacer.collect(
                new GeneratedFileCache(cacheDir), tmp, 0L, null);

        assertTrue(links.isEmpty(), "host files reached through symlinks must not surface");
    }

    @Test
    void failsClosedOnWindowsWithoutDescriptorRelativeAccess() throws Exception {
        tmp = Files.createTempDirectory("artifacts-");
        Path safe = Files.writeString(tmp.resolve("safe.txt"), "safe");
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            IOException error = assertThrows(IOException.class, () -> WorkspaceArtifactSurfacer.readNoFollow(
                    tmp, tmp.toRealPath(), safe, 4));
            assertTrue(error.getMessage().contains("SecureDirectoryStream"));
        } finally {
            if (originalOs == null) System.clearProperty("os.name");
            else System.setProperty("os.name", originalOs);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void readsWithoutReopeningTheOriginalPath() throws Exception {
        tmp = Files.createTempDirectory("artifacts-");
        Path artifact = Files.writeString(tmp.resolve("safe.txt"), "safe");
        java.nio.file.SecureDirectoryStream<Path> directory = mock(
                java.nio.file.SecureDirectoryStream.class);
        try (var channel = java.nio.channels.FileChannel.open(artifact, StandardOpenOption.READ)) {
            var attributes = mock(java.nio.file.attribute.BasicFileAttributeView.class);
            when(attributes.readAttributes()).thenReturn(Files.readAttributes(
                    artifact, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
            when(directory.getFileAttributeView(eq(artifact.getFileName()),
                    eq(java.nio.file.attribute.BasicFileAttributeView.class), any())).thenReturn(attributes);
            when(directory.newByteChannel(eq(artifact.getFileName()), any())).thenReturn(channel);
            try (var files = mockStatic(Files.class, CALLS_REAL_METHODS)) {
                files.when(() -> Files.newDirectoryStream(tmp)).thenReturn(directory);
                files.when(() -> Files.createLink(any(Path.class), eq(artifact)))
                        .thenThrow(new UnsupportedOperationException("hard links unavailable"));

                assertArrayEquals("safe".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        WorkspaceArtifactSurfacer.readDescriptorRelative(tmp, artifact, 4));
            }
        }
    }

    @Test
    @DisplayName("Null / non-existent working dir and null cache are safe no-ops")
    void edgeCasesAreSafe() throws Exception {
        cacheDir = Files.createTempDirectory("cache-");
        GeneratedFileCache cache = new GeneratedFileCache(cacheDir);
        assertTrue(WorkspaceArtifactSurfacer.collect(cache, null, 0L, null).isEmpty());
        assertTrue(WorkspaceArtifactSurfacer.collect(cache, Path.of("/no/such/dir/xyz"), 0L, null).isEmpty());
        assertTrue(WorkspaceArtifactSurfacer.collect(null, Path.of("."), 0L, null).isEmpty());
    }
}
