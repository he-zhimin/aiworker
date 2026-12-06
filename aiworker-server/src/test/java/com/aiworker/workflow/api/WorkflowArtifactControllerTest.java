package com.aiworker.workflow.api;

import com.aiworker.aiworkerApplication;
import com.aiworker.common.result.R;
import com.aiworker.workflow.artifact.ArtifactContract;
import com.aiworker.workflow.artifact.ArtifactFileSpec;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.model.WorkflowRunArtifactEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import org.junit.jupiter.api.AfterEach;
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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:artifact_ctrl_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.workflow.run-workspace.root=${java.io.tmpdir}/aiworker-artifact-test-${random.uuid}"
})
class WorkflowArtifactControllerTest {

    @Autowired WorkflowArtifactController controller;
    @Autowired WorkflowRunMapper runs;
    @Autowired RunArtifactService artifacts;
    @Autowired RunWorkspaceService runWorkspace;

    private final List<long[]> created = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (long[] ids : created) {
            try {
                runWorkspace.delete(ids[0], ids[1]);
            } catch (RuntimeException ignored) {
                // best-effort temp cleanup
            }
        }
    }

    @Test
    void listsOnlyArtifactsBelongingToTheCallersWorkspace() {
        long runId = createRun(99L);
        collectReport(99L, runId, "hello");

        R<List<WorkflowRunArtifactEntity>> own = controller.list(runId, 99L);
        assertEquals(200, own.getCode());
        assertEquals(1, own.getData().size());
        assertEquals("out/report.md", own.getData().get(0).getRelativePath());

        R<List<WorkflowRunArtifactEntity>> foreign = controller.list(runId, 100L);
        assertNotEquals(200, foreign.getCode());
        assertTrue(foreign.getMsg().contains("run not found"));
        assertTrue(foreign.getMsg().contains(Long.toString(runId)));
    }

    @Test
    void downloadsContentWithManifestMediaTypeAndLength() throws IOException {
        long runId = createRun(99L);
        WorkflowRunArtifactEntity artifact = collectReport(99L, runId, "hello");

        ResponseEntity<?> response = controller.download(runId, artifact.getId(), 99L);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("text/markdown", response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE));
        assertTrue(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION).contains("report.md"));
        assertEquals(5L, response.getHeaders().getContentLength());
        try (var in = ((Resource) response.getBody()).getInputStream()) {
            assertEquals("hello", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void crossWorkspaceDownloadIsNotFound() {
        long runId = createRun(99L);
        WorkflowRunArtifactEntity artifact = collectReport(99L, runId, "hello");

        ResponseEntity<?> response = controller.download(runId, artifact.getId(), 100L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("run not found"));
    }

    @Test
    void downloadRejectsArtifactFromAnotherRun() {
        long firstRun = createRun(99L);
        WorkflowRunArtifactEntity artifact = collectReport(99L, firstRun, "hello");
        long secondRun = createRun(99L);

        ResponseEntity<?> response = controller.download(secondRun, artifact.getId(), 99L);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("artifact not found"));
    }

    @Test
    void downloadFailsWithConflictWhenContentChangedAfterManifest() throws IOException {
        long runId = createRun(99L);
        WorkflowRunArtifactEntity artifact = collectReport(99L, runId, "hello");
        Files.writeString(runWorkspace.resolveExisting(99L, runId).resolve("out/report.md"), "tampered");

        ResponseEntity<?> response = controller.download(runId, artifact.getId(), 99L);

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertTrue(((R<?>) response.getBody()).getMsg().contains("artifact_content_changed"));
    }

    private long createRun(long workspaceId) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L);
        run.setRevisionId(1L);
        run.setWorkspaceId(workspaceId);
        run.setState("succeeded");
        runs.insert(run);
        created.add(new long[]{workspaceId, run.getId()});
        return run.getId();
    }

    private WorkflowRunArtifactEntity collectReport(long workspaceId, long runId, String content) {
        try {
            Path workspace = runWorkspace.ensure(workspaceId, runId);
            Files.createDirectories(workspace.resolve("out"));
            Files.writeString(workspace.resolve("out/report.md"), content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        ArtifactContract contract = new ArtifactContract("text", List.of(), 1024L,
                List.of(new ArtifactFileSpec("out/report.md", "text/markdown", true)));
        return artifacts.collect(runId, workspaceId, "review", 1, 0, workspaceRoot(workspaceId, runId), contract)
                .get(0);
    }

    private Path workspaceRoot(long workspaceId, long runId) {
        return runWorkspace.resolveExisting(workspaceId, runId);
    }
}
