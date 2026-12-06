package com.aiworker.workflow.api;

import com.aiworker.aiworkerApplication;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunEventEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.repository.WorkflowRunEventMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.DagRunSnapshot;
import com.aiworker.workflow.runtime.DagRunSnapshotService;
import com.aiworker.workflow.runtime.PayloadStore;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.2 acceptance: workbench read APIs stay workspace-scoped, events are
 * incremental, file access rejects escapes and binaries, non-repo runs degrade
 * gracefully, and the terminal fails closed without the sandbox.
 */
@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p10_workbench_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase10-workbench-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.sandbox.enabled=false",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.notification.retention-initial-delay-ms=3600000",
        "aiworker.notification.retention-interval-ms=3600000"
})
class RunWorkbenchControllerTest {

    private static final long WS = 1L;
    private static final long FOREIGN_WS = 4242L;

    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunEventMapper eventMapper;
    @Autowired WorkflowDagAttemptMapper attemptMapper;
    @Autowired WorkflowRevisionMapper revisionMapper;
    @Autowired RunWorkspaceService runWorkspace;
    @Autowired PayloadStore payloads;
    @Autowired ObjectMapper json;

    private String token;
    private long runId;
    private Path runDir;

    @BeforeEach
    void setUp() throws Exception {
        UserEntity admin = authService.findByUsername("admin");
        assertNotNull(admin);
        token = authService.generateToken(admin);

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(1L);
        run.setRevisionId(2L);
        run.setWorkspaceId(WS);
        run.setState("succeeded");
        run.setTriggeredBy("manual");
        run.setStartedAt(LocalDateTime.now().minusMinutes(1));
        run.setCreateTime(LocalDateTime.now().minusMinutes(2));
        run.setRuntimeVersion(DagRunSnapshotService.RUNTIME_VERSION);
        DagRunSnapshot snapshot = new DagRunSnapshot(DagRunSnapshotService.RUNTIME_VERSION, "2.0",
                "{\"nodes\":[{\"name\":\"build\"}],\"edges\":[]}", Map.of(), WS, 1L, 2L);
        run.setSnapshotRef(payloads.storeJson(WS, snapshot));
        runs.insert(run);
        runId = run.getId();

        runDir = runWorkspace.ensure(WS, runId);
        Files.createDirectories(runDir.resolve("sub"));
        Files.writeString(runDir.resolve("sub").resolve("a.txt"), "hello workbench", StandardCharsets.UTF_8);
        Files.write(runDir.resolve("blob.bin"), new byte[]{1, 0, 2, 3});

        for (long seq = 1; seq <= 3; seq++) {
            WorkflowRunEventEntity event = new WorkflowRunEventEntity();
            event.setRunId(runId);
            event.setWorkspaceId(WS);
            event.setEventSeq(seq);
            event.setEventId("evt-" + runId + "-" + seq);
            event.setEventType("node_started");
            event.setNodeName("build");
            event.setPayloadJson("{}");
            event.setCreatedAt(Instant.now());
            eventMapper.insert(event);
        }

        WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
        attempt.setRunId(runId);
        attempt.setWorkspaceId(WS);
        attempt.setNodeName("build");
        attempt.setAttemptNo(1);
        attempt.setReworkNo(0);
        attempt.setDispatchKey("remote:" + runId + ":build:1:0:0");
        attempt.setState("succeeded");
        attempt.setGeneration(0L);
        attempt.setCreatedAt(Instant.now());
        attempt.setCompletedAt(Instant.now());
        attemptMapper.insert(attempt);
    }

    @Test
    void graphEventsAttemptsAndCheckpointsServeOwnedRun() throws Exception {
        JsonNode graph = data(get("/api/v1/workflows/runs/" + runId + "/graph", WS));
        assertEquals("build", graph.get("nodes").get(0).get("name").asText());

        JsonNode events = data(get("/api/v1/workflows/runs/" + runId + "/events?afterSeq=1&limit=1", WS));
        assertEquals(1, events.size());
        assertEquals(2, events.get(0).get("eventSeq").asLong());

        JsonNode attempts = data(get("/api/v1/workflows/runs/" + runId + "/attempts", WS));
        assertEquals(1, attempts.size());
        assertEquals("remote:" + runId + ":build:1:0:0", attempts.get(0).get("dispatchKey").asText());

        JsonNode created = data(post("/api/v1/workflows/runs/" + runId + "/checkpoints", WS,
                Map.of("label", "pre-release")));
        long checkpointId = created.get("id").asLong();
        JsonNode listed = data(get("/api/v1/workflows/runs/" + runId + "/checkpoints", WS));
        assertEquals(1, listed.size());
        assertOk(post("/api/v1/workflows/runs/" + runId + "/checkpoints/" + checkpointId + "/restore", WS, null));
    }

    @Test
    void legacyRunGraphUsesItsPublishedRevision() throws Exception {
        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setId(2L);
        revision.setWorkflowId(1L);
        revision.setRevision(2);
        revision.setSchemaVersion("1.0");
        revision.setGraphJson("""
                {
                  "schemaVersion": "1.0",
                  "steps": [
                    {"name": "requirement_analysis", "nodeKind": "agent"},
                    {"name": "solution_design", "nodeKind": "agent"},
                    {"name": "coding", "nodeKind": "agent"},
                    {"name": "testing", "nodeKind": "agent"},
                    {"name": "code_review", "nodeKind": "agent"},
                    {"name": "delivery", "nodeKind": "agent"}
                  ],
                  "edges": []
                }
                """);
        revisionMapper.insert(revision);

        WorkflowRunEntity legacy = runs.selectById(runId);
        legacy.setRuntimeVersion(null);
        legacy.setSnapshotRef(null);
        runs.updateById(legacy);

        JsonNode graph = data(get("/api/v1/workflows/runs/" + runId + "/graph", WS));
        assertEquals(6, graph.get("steps").size());
        assertEquals("requirement_analysis", graph.get("steps").get(0).get("name").asText());
        assertEquals("delivery", graph.get("steps").get(5).get("name").asText());
    }

    @Test
    void crossWorkspaceAccessIsNotFound() {
        assertEquals(404, get("/api/v1/workflows/runs/" + runId + "/graph", FOREIGN_WS)
                .getStatusCode().value());
        assertEquals(404, get("/api/v1/workflows/runs/" + runId + "/events", FOREIGN_WS)
                .getStatusCode().value());
        assertEquals(404, get("/api/v1/workflows/runs/" + runId + "/files", FOREIGN_WS)
                .getStatusCode().value());
        assertEquals(404, get("/api/v1/workflows/runs/" + runId + "/scm", FOREIGN_WS)
                .getStatusCode().value());
    }

    @Test
    void fileBrowserRejectsEscapesAndBinaries() throws Exception {
        JsonNode root = data(get("/api/v1/workflows/runs/" + runId + "/files", WS));
        assertTrue(root.get("entries").toString().contains("sub"));

        JsonNode sub = data(get("/api/v1/workflows/runs/" + runId + "/files?path=sub", WS));
        assertTrue(sub.get("entries").toString().contains("a.txt"));

        assertEquals(400, get("/api/v1/workflows/runs/" + runId + "/files?path=..", WS)
                .getStatusCode().value());
        assertEquals(400, get("/api/v1/workflows/runs/" + runId + "/files?path=/etc", WS)
                .getStatusCode().value());

        JsonNode content = data(get("/api/v1/workflows/runs/" + runId
                + "/files/content?path=sub/a.txt", WS));
        assertEquals("hello workbench", content.get("content").asText());

        assertEquals(415, get("/api/v1/workflows/runs/" + runId
                + "/files/content?path=blob.bin", WS).getStatusCode().value());
        assertEquals(400, get("/api/v1/workflows/runs/" + runId
                + "/files/content?path=../outside.txt", WS).getStatusCode().value());
        assertEquals(404, get("/api/v1/workflows/runs/" + runId
                + "/files/content?path=missing.txt", WS).getStatusCode().value());
    }

    @Test
    void scmNonRepositoryDegradesAndTerminalFailsClosed() throws Exception {
        JsonNode scm = data(get("/api/v1/workflows/runs/" + runId + "/scm", WS));
        assertFalse(scm.get("repository").asBoolean());
        assertEquals(0, scm.get("repos").size());

        ResponseEntity<String> terminal = post("/api/v1/workflows/runs/" + runId + "/terminal", WS,
                Map.of("command", "echo hi", "timeoutSecs", 5));
        assertEquals(409, terminal.getStatusCode().value(), terminal.getBody());
        assertTrue(terminal.getBody().contains("sandbox"), terminal.getBody());
    }

    private JsonNode data(ResponseEntity<String> response) throws Exception {
        assertEquals(200, response.getStatusCode().value(), response.getBody());
        JsonNode body = json.readTree(response.getBody());
        assertEquals(200, body.get("code").asInt(), response.getBody());
        return body.get("data");
    }

    private ResponseEntity<String> get(String path, long workspaceId) {
        return exchange(path, workspaceId, null, HttpMethod.GET);
    }

    private ResponseEntity<String> post(String path, long workspaceId, Object body) {
        return exchange(path, workspaceId, body, HttpMethod.POST);
    }

    private ResponseEntity<String> exchange(String path, long workspaceId, Object body, HttpMethod method) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        headers.set("X-Workspace-Id", String.valueOf(workspaceId));
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private void assertOk(ResponseEntity<String> response) {
        assertEquals(200, response.getStatusCode().value(), response.getBody());
    }
}
