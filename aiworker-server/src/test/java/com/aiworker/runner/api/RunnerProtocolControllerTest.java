package com.aiworker.runner.api;

import com.aiworker.common.result.R;
import com.aiworker.runner.RunnerLeaseMismatchException;
import com.aiworker.runner.RunnerWorkspaceArchive;
import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.service.RunnerRegistryService;
import com.aiworker.runner.service.RunnerTaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunnerProtocolControllerTest {

    @Mock RunnerRegistryService registry;
    @Mock RunnerTaskService tasks;
    @Mock RunnerWorkspaceArchive archives;

    private RunnerProtocolController controller;

    @BeforeEach
    void setUp() {
        controller = new RunnerProtocolController(registry, tasks, archives);
        ReflectionTestUtils.setField(controller, "serverVersion", "2.1.0");
    }

    @Test
    void unknownTokenIs401() {
        when(registry.authenticate("rnr_bad")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.heartbeat("rnr_bad",
                new RunnerProtocolController.HeartbeatBody("1.4.0", 1));

        assertEquals(401, response.getStatusCode().value());
        assertEquals(401, ((R<?>) response.getBody()).getCode());
    }

    @Test
    void heartbeatReturnsNegotiatedProtocolAndLease() {
        when(registry.authenticate("rnr_ok")).thenReturn(Optional.of(runner(5L, 7L)));
        when(registry.heartbeat(5L, "1.4.0", 1)).thenReturn(true);
        when(registry.leaseSeconds()).thenReturn(60L);

        ResponseEntity<?> response = controller.heartbeat("rnr_ok",
                new RunnerProtocolController.HeartbeatBody("1.4.0", 1));

        assertEquals(200, response.getStatusCode().value());
        RunnerProtocolController.HeartbeatResult result =
                (RunnerProtocolController.HeartbeatResult) ((R<?>) response.getBody()).getData();
        assertEquals("2.1.0", result.serverVersion());
        assertEquals(1, result.protocolVersion());
        assertEquals(60L, result.leaseSeconds());
    }

    @Test
    void claimWithEmptyQueueIs204() {
        when(registry.authenticate("rnr_ok")).thenReturn(Optional.of(runner(5L, 7L)));
        when(tasks.claim(5L, 7L)).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.claim("rnr_ok");

        assertEquals(204, response.getStatusCode().value());
    }

    @Test
    void staleResultIs409WithTaskId() {
        when(registry.authenticate("rnr_ok")).thenReturn(Optional.of(runner(5L, 7L)));
        when(tasks.find(9L)).thenReturn(task(9L, 5L));
        when(tasks.complete(9L, 5L, "lease_old", 0, null))
                .thenThrow(new RunnerLeaseMismatchException("stale runner lease on result: taskId=9, runnerId=5, leaseId=lease_old"));

        ResponseEntity<?> response = controller.result("rnr_ok", 9L,
                new RunnerProtocolController.ResultBody("lease_old", 0, null));

        assertEquals(409, response.getStatusCode().value());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("taskId=9"));
    }

    @Test
    void foreignTaskIs404() {
        when(registry.authenticate("rnr_ok")).thenReturn(Optional.of(runner(5L, 7L)));
        when(tasks.find(9L)).thenReturn(task(9L, 8L));

        ResponseEntity<?> response = controller.downloadWorkspace("rnr_ok", 9L);

        assertEquals(404, response.getStatusCode().value());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("runnerId=5"));
    }

    @Test
    void nonZipUploadIs400WithoutTouchingTheWorkspace() {
        when(registry.authenticate("rnr_ok")).thenReturn(Optional.of(runner(5L, 7L)));
        when(tasks.find(9L)).thenReturn(task(9L, 5L));
        org.mockito.Mockito.doThrow(new IllegalArgumentException("not a zip archive: runId=11"))
                .when(archives).importArchive(anyLong(), anyLong(), any(InputStream.class));

        ResponseEntity<?> response = controller.uploadWorkspace("rnr_ok", 9L,
                "junk".getBytes());

        assertEquals(400, response.getStatusCode().value());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("runId=11"));
    }

    private static WorkflowRunnerEntity runner(long id, long workspaceId) {
        WorkflowRunnerEntity runner = new WorkflowRunnerEntity();
        runner.setId(id);
        runner.setWorkspaceId(workspaceId);
        runner.setProtocolVersion(1);
        return runner;
    }

    private static RunnerTaskEntity task(long id, long runnerId) {
        RunnerTaskEntity task = new RunnerTaskEntity();
        task.setId(id);
        task.setRunnerId(runnerId);
        task.setWorkspaceId(7L);
        task.setRunId(11L);
        return task;
    }
}
