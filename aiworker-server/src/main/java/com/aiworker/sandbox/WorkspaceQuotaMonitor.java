package com.aiworker.sandbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class WorkspaceQuotaMonitor implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceQuotaMonitor.class);

    private final Path workspace;
    private final long quotaBytes;
    private final Runnable stopAction;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "aiworker-workspace-quota");
        thread.setDaemon(true);
        return thread;
    });

    private volatile long observedBytes = -1;
    private volatile boolean exceeded;
    private IllegalStateException failure;

    WorkspaceQuotaMonitor(Path workspace, long quotaBytes, Runnable stopAction) {
        if (quotaBytes <= 0) {
            throw new IllegalArgumentException("Sandbox disk quota must be positive");
        }
        this.workspace = workspace;
        this.quotaBytes = quotaBytes;
        this.stopAction = stopAction;
    }

    void start() {
        executor.scheduleAtFixedRate(this::checkQuietly, 0, 50, TimeUnit.MILLISECONDS);
    }

    synchronized void check() {
        if (exceeded) {
            return;
        }
        try {
            observedBytes = measure(workspace);
            if (observedBytes > quotaBytes) {
                exceed(new IllegalStateException("Sandbox workspace quota exceeded: actual="
                        + observedBytes + " bytes, limit=" + quotaBytes + " bytes, workspace="
                        + workspace.toAbsolutePath()));
            }
        } catch (Exception e) {
            exceed(new IllegalStateException("Unable to enforce sandbox workspace quota: actual="
                    + observedBytes + " bytes, limit=" + quotaBytes + " bytes, workspace="
                    + workspace.toAbsolutePath(), e));
        }
    }

    boolean isExceeded() {
        return exceeded;
    }

    long observedBytes() {
        return observedBytes;
    }

    IllegalStateException failure() {
        return failure;
    }

    private void exceed(IllegalStateException error) {
        failure = error;
        exceeded = true;
        try {
            stopAction.run();
        } catch (RuntimeException e) {
            log.warn("[Sandbox] Failed to stop container after workspace quota violation", e);
        }
    }

    private void checkQuietly() {
        try {
            check();
        } catch (RuntimeException e) {
            log.warn("[Sandbox] Workspace quota monitor failed", e);
        }
    }

    static FileVisitResult visitFailure(Path file, IOException error, Path root) throws IOException {
        if (error instanceof NoSuchFileException && !file.equals(root)) {
            return FileVisitResult.CONTINUE;
        }
        throw error;
    }

    private static long measure(Path root) throws IOException {
        long[] total = {0L};
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    total[0] = Math.addExact(total[0], attrs.size());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                return visitFailure(file, error, root);
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                return error == null ? FileVisitResult.CONTINUE : visitFailure(dir, error, root);
            }
        });
        return total[0];
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
