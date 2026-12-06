package com.aiworker.workflow.api;

import com.aiworker.aiworkerApplication;
import com.aiworker.common.result.R;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.RunPreviewMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.RunPreviewEntity;
import com.aiworker.workflow.runtime.RunPreviewService;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:preview_ctrl_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.run-workspace.root=${java.io.tmpdir}/aiworker-preview-test-${random.uuid}",
        "aiworker.workflow.preview.enabled=true"
})
class WorkflowPreviewControllerTest {

    @Autowired WorkflowPreviewController controller;
    @Autowired RunPreviewService previews;
    @Autowired RunPreviewMapper previewMapper;
    @Autowired RunWorkspaceService runWorkspace;
    @Autowired WorkflowRunMapper runs;

    @Test
    void servesPublishedPreviewWithNoSniffHeader() throws IOException {
        long runId = createRun();
        publishIndex(runId, "<h1>preview</h1>");

        ResponseEntity<?> response = controller.get(runId, "/", 99L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("nosniff", response.getHeaders().getFirst("X-Content-Type-Options"));
        assertTrue(response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE).startsWith("text/html"));
        try (var in = ((Resource) response.getBody()).getInputStream()) {
            assertEquals("<h1>preview</h1>", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void crossWorkspacePreviewIsNotFound() throws IOException {
        long runId = createRun();
        publishIndex(runId, "<h1>preview</h1>");

        ResponseEntity<?> response = controller.get(runId, "/", 100L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("preview not found"));
    }

    @Test
    void expiredPreviewReturnsGone() throws IOException {
        long runId = createRun();
        RunPreviewEntity entity = publishIndex(runId, "<h1>preview</h1>");
        entity.setExpiresAt(Instant.now().minusSeconds(60));
        previewMapper.updateById(entity);

        ResponseEntity<?> response = controller.get(runId, "/index.html", 99L);

        assertEquals(HttpStatus.GONE, response.getStatusCode());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("expired"));
    }

    @Test
    void traversalPathsAreRejected() throws IOException {
        long runId = createRun();
        publishIndex(runId, "<h1>preview</h1>");

        ResponseEntity<?> response = controller.get(runId, "../secret.txt", 99L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    private long createRun() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L);
        run.setRevisionId(1L);
        run.setWorkspaceId(99L);
        run.setState("succeeded");
        runs.insert(run);
        return run.getId();
    }

    private RunPreviewEntity publishIndex(long runId, String html) throws IOException {
        Path workspace = runWorkspace.ensure(99L, runId);
        Files.writeString(workspace.resolve("index.html"), html);
        return previews.publish(runId, 99L, "");
    }
}
