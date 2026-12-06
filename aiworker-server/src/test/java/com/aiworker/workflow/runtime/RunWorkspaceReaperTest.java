package com.aiworker.workflow.runtime;

import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.RunCheckpointMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class RunWorkspaceReaperTest {

    private static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir Path tempDir;

    private final WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
    private final RunCheckpointMapper checkpoints = mock(RunCheckpointMapper.class);
    private final Map<Long, WorkflowRunEntity> rows = new HashMap<>();
    private RunWorkspaceService runWorkspace;

    @BeforeEach
    void setUp() {
        runWorkspace = new RunWorkspaceService(tempDir.toString(), true);
        when(runs.selectById(anyLong())).thenAnswer(invocation -> rows.get(invocation.getArgument(0)));
        when(checkpoints.delete(any())).thenReturn(1);
    }

    @Test
    void reapsOnlyFinishedRunsPastRetention() throws Exception {
        row(1L, "succeeded", LocalDateTime.parse("2026-11-20T00:00:00"));
        row(2L, "succeeded", LocalDateTime.parse("2026-12-01T00:00:00"));
        row(3L, "running", LocalDateTime.parse("2026-11-20T00:00:00"));
        row(4L, "paused", LocalDateTime.parse("2026-11-20T00:00:00"));
        for (long id = 1; id <= 4; id++) {
            runWorkspace.ensure(99L, id);
        }
        Path expiredCheckpoints = Files.createDirectories(
                tempDir.resolve(".checkpoints/99/1/9001"));
        Files.writeString(expiredCheckpoints.resolve("manifest.json"), "[]");

        int removed = reaper().sweep();

        assertEquals(1, removed);
        assertFalse(Files.exists(tempDir.resolve("99/1")));
        assertFalse(Files.exists(tempDir.resolve(".checkpoints/99/1")));
        assertTrue(Files.exists(tempDir.resolve("99/2")));
        assertTrue(Files.exists(tempDir.resolve("99/3")));
        assertTrue(Files.exists(tempDir.resolve("99/4")));
        verify(checkpoints).delete(any());
    }

    @Test
    void orphanDirectoryWithoutRunRowIsReapedAfterGrace() throws Exception {
        runWorkspace.ensure(99L, 5L);
        runWorkspace.ensure(99L, 6L);
        Files.setLastModifiedTime(tempDir.resolve("99/5"),
                FileTime.from(NOW.minusSeconds(25 * 3600)));

        int removed = reaper().sweep();

        assertEquals(1, removed);
        assertFalse(Files.exists(tempDir.resolve("99/5")));
        assertTrue(Files.exists(tempDir.resolve("99/6")));
    }

    @Test
    void reaperFailureOnOneRunDoesNotAbortTheBatch() {
        row(1L, "succeeded", LocalDateTime.parse("2026-11-20T00:00:00"));
        row(2L, "succeeded", LocalDateTime.parse("2026-11-20T00:00:00"));
        RunWorkspaceService flaky = spy(runWorkspace);
        doThrow(new IllegalStateException("disk busy")).when(flaky).delete(99L, 1L);

        int removed = new RunWorkspaceReaper(flaky, runs, checkpoints, CLOCK, 168, 24).sweep();

        assertEquals(1, removed);
        assertFalse(Files.exists(tempDir.resolve("99/2")));
    }

    @Test
    void disabledWorkspaceServiceSkipsSweep() {
        RunWorkspaceService disabled = new RunWorkspaceService(tempDir.toString(), false);

        assertEquals(0, new RunWorkspaceReaper(disabled, runs, checkpoints, CLOCK, 168, 24).sweep());
        verifyNoInteractions(runs);
    }

    private RunWorkspaceReaper reaper() {
        return new RunWorkspaceReaper(runWorkspace, runs, checkpoints, CLOCK, 168, 24);
    }

    private void row(long runId, String state, LocalDateTime completedAt) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(runId);
        run.setWorkspaceId(99L);
        run.setState(state);
        run.setCompletedAt(completedAt);
        rows.put(runId, run);
        try {
            runWorkspace.ensure(99L, runId);
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }
}
