package com.aiworker.runner;

import com.aiworker.aiworkerApplication;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.runner.model.RunnerTaskEntity;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.repository.RunnerTaskMapper;
import com.aiworker.runner.repository.WorkflowRunnerMapper;
import com.aiworker.runner.service.RunnerRegistryService;
import com.aiworker.runner.service.RunnerTaskService;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.DagExecution;
import com.aiworker.workflow.runtime.RemoteWorkflowAdapter;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workflow.runtime.StepResult;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.aiworker.workflow.runtime.WorkflowRunContext;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 9 acceptance: runner registration, outbound remote DAG node execution
 * over the wire protocol, workspace round-trip, lease fencing, tenant fences
 * and run cancellation.
 */
@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p9_acceptance_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase9-acceptance-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.workflow.remote.enabled=true",
        "aiworker.workflow.remote.poll-interval-ms=50",
        "aiworker.workflow.remote.expiry-initial-delay-ms=3600000",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000"
})
class Phase9RunnerAcceptanceTest {

    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;
    @Autowired RunnerRegistryService registry;
    @Autowired RunnerTaskService tasks;
    @Autowired RemoteWorkflowAdapter adapter;
    @Autowired WorkflowMapper workflows;
    @Autowired WorkflowRevisionMapper revisions;
    @Autowired WorkflowRunMapper runs;
    @Autowired RunnerTaskMapper runnerTasks;
    @Autowired WorkflowRunnerMapper runners;
    @Autowired RunWorkspaceService runWorkspace;
    @Autowired ObjectMapper json;

    private String adminToken;

    @BeforeEach
    void setUp() {
        UserEntity admin = authService.findByUsername("admin");
        assertNotNull(admin, "seeded admin user is required");
        adminToken = authService.generateToken(admin);
    }

    @Test
    void remoteNodeExecutesThroughRunnerProtocol() throws Exception {
        String tag = tag();
        long workspace = 1L;
        JsonNode registration = data(post("/api/v1/runners", adminToken, workspace,
                Map.of("name", "p9-runner-" + tag, "version", "1.0.0", "protocolVersion", 1,
                        "capabilitiesJson", "[\"shell\"]")));
        String runnerToken = registration.get("token").asText();
        assertTrue(runnerToken.startsWith("rnr_"));
        assertTrue(storedOnlyAsHash(runnerToken), "plaintext token must never be stored");

        long runId = seedRunningRun(tag, workspace);
        Path runDir = runWorkspace.ensure(workspace, runId);
        Files.writeString(runDir.resolve("seed.txt"), "before-" + tag, StandardCharsets.UTF_8);

        WorkflowStep step = new WorkflowStep("build", null, null, null,
                new StepMode.Remote("make build", 30), null, null, "out", "json",
                null, null, null, null, NodeKind.REMOTE, null);
        WorkflowRunContext context = new WorkflowRunContext(runId, workspace, 1L, 1L, Map.of());
        WorkflowLease lease = new WorkflowLease(runId, workspace, "p9-owner-" + tag, 0L,
                java.time.Instant.now().plusSeconds(600));
        DagExecution execution = new DagExecution(lease, 1, 0, "p9-" + tag, "build");

        StepResult result;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<StepResult> future = executor.submit(() -> adapter.execute(step, context, execution));

            JsonNode claimed = awaitClaim(runnerToken);
            long taskId = claimed.get("taskId").asLong();
            String leaseId = claimed.get("leaseId").asText();
            assertEquals("make build", claimed.get("command").asText());
            assertEquals(30, claimed.get("timeoutSeconds").asInt());
            assertEquals(runId, claimed.get("runId").asLong());

            ResponseEntity<byte[]> download = rest.exchange("/api/v1/runners/protocol/tasks/" + taskId + "/workspace",
                    HttpMethod.GET, new HttpEntity<>(runnerHeaders(runnerToken)), byte[].class);
            assertEquals(HttpStatus.OK, download.getStatusCode());
            assertTrue(download.getBody() != null && download.getBody().length > 0);

            ResponseEntity<String> stale = protocolPost("/api/v1/runners/protocol/tasks/" + taskId + "/result",
                    runnerToken, Map.of("leaseId", "lease_stale", "exitCode", 0));
            assertEquals(HttpStatus.CONFLICT, stale.getStatusCode(), stale.getBody());

            ResponseEntity<String> uploaded = rest.exchange("/api/v1/runners/protocol/tasks/" + taskId + "/workspace",
                    HttpMethod.POST, new HttpEntity<>(download.getBody(), runnerHeaders(runnerToken)), String.class);
            assertEquals(HttpStatus.OK, uploaded.getStatusCode(), uploaded.getBody());
            assertTrue(Files.exists(runDir.resolve("seed.txt")));

            JsonNode heartbeat = data(protocolPost("/api/v1/runners/protocol/tasks/" + taskId + "/heartbeat",
                    runnerToken, Map.of("leaseId", leaseId)));
            assertEquals(taskId, heartbeat.get("taskId").asLong());
            assertFalse(heartbeat.get("cancelRequested").asBoolean());

            JsonNode completed = data(protocolPost("/api/v1/runners/protocol/tasks/" + taskId + "/result",
                    runnerToken, Map.of("leaseId", leaseId, "exitCode", 0)));
            assertEquals("succeeded", completed.get("status").asText());

            result = future.get(10, TimeUnit.SECONDS);
            assertEquals(StepResult.State.SUCCEEDED, result.state(), result.errorMessage());
            Map<?, ?> output = (Map<?, ?>) result.outputValue();
            assertEquals(taskId, output.get("taskId"));
            assertEquals(0, output.get("exitCode"));
        }
    }

    @Test
    void protocolMismatchAndCrossWorkspaceAreRejected() throws Exception {
        String tag = tag();
        long workspace = 2L;
        JsonNode registration = data(post("/api/v1/runners", adminToken, workspace,
                Map.of("name", "p9-mismatch-" + tag, "protocolVersion", 1)));
        String runnerToken = registration.get("token").asText();

        ResponseEntity<String> mismatch = protocolPost("/api/v1/runners/protocol/heartbeat",
                runnerToken, Map.of("version", "1.0.0", "protocolVersion", 99));
        assertEquals(HttpStatus.CONFLICT, mismatch.getStatusCode(), mismatch.getBody());
        assertTrue(mismatch.getBody().contains("runnerProtocolVersion=99"), mismatch.getBody());

        long runId = seedRunningRun(tag, workspace);
        RunnerTaskEntity task = tasks.submit(workspace, runId, "build", 1, 0, 0L,
                "p9-foreign-" + tag, "true", 30);
        RunnerRegistryService.Registration foreign = registry.register(3L, null,
                "p9-foreign-runner-" + tag, "1.0.0", 1, null);

        ResponseEntity<String> foreignResult = protocolPost(
                "/api/v1/runners/protocol/tasks/" + task.getId() + "/result", foreign.token(),
                Map.of("leaseId", "lease_x", "exitCode", 0));
        assertEquals(HttpStatus.NOT_FOUND, foreignResult.getStatusCode(), foreignResult.getBody());
        assertTrue(foreignResult.getBody().contains("taskId=" + task.getId()), foreignResult.getBody());
    }

    @Test
    void cancelRunningAndPausedRuns() {
        String tag = tag();
        long workspace = 3L;
        long runningId = seedRunningRun(tag, workspace);
        RunnerTaskEntity queued = tasks.submit(workspace, runningId, "build", 1, 0, 0L,
                "p9-cancel-" + tag, "true", 30);

        JsonNode cancelled = data(post("/api/v1/workflows/runs/" + runningId + "/cancel",
                adminToken, workspace, Map.of()));
        assertEquals("cancelling", cancelled.get("state").asText());
        WorkflowRunEntity running = runs.selectById(runningId);
        assertNotNull(running.getCancelRequestedAt());
        assertEquals(RunnerTaskService.STATUS_CANCELLED, runnerTasks.selectById(queued.getId()).getStatus());

        WorkflowRunEntity paused = new WorkflowRunEntity();
        paused.setWorkflowId(running.getWorkflowId());
        paused.setRevisionId(running.getRevisionId());
        paused.setWorkspaceId(workspace);
        paused.setState("paused");
        paused.setCreateTime(LocalDateTime.now());
        paused.setCurrentReworkNo(0);
        paused.setDeleted(0);
        runs.insert(paused);

        JsonNode pausedCancel = data(post("/api/v1/workflows/runs/" + paused.getId() + "/cancel",
                adminToken, workspace, Map.of()));
        assertEquals("cancelled", pausedCancel.get("state").asText());
        assertEquals("cancelled", runs.selectById(paused.getId()).getState());

        ResponseEntity<String> terminal = post("/api/v1/workflows/runs/" + paused.getId() + "/cancel",
                adminToken, workspace, Map.of());
        assertEquals(HttpStatus.CONFLICT, terminal.getStatusCode(), terminal.getBody());

        ResponseEntity<String> foreign = post("/api/v1/workflows/runs/" + runningId + "/cancel",
                adminToken, 2L, Map.of());
        assertEquals(HttpStatus.NOT_FOUND, foreign.getStatusCode(), foreign.getBody());
    }

    private long seedRunningRun(String tag, long workspace) {
        WorkflowEntity workflow = new WorkflowEntity();
        workflow.setWorkspaceId(workspace);
        workflow.setName("p9-workflow-" + tag);
        workflow.setDescription("phase9 acceptance workflow");
        workflow.setEnabled(true);
        workflow.setCreatedBy(0L);
        workflow.setDeleted(0);
        workflow.setCreateTime(LocalDateTime.now());
        workflow.setUpdateTime(LocalDateTime.now());
        workflows.insert(workflow);

        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setWorkflowId(workflow.getId());
        revision.setRevision(1);
        revision.setGraphJson("{\"schemaVersion\":\"2.0\",\"steps\":[{\"name\":\"build\","
                + "\"mode\":{\"type\":\"remote\",\"command\":\"make build\"},\"nodeKind\":\"REMOTE\"}],"
                + "\"edges\":[]}");
        revision.setSchemaVersion("2.0");
        revision.setPublishedBy(0L);
        revisions.insert(revision);

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(workflow.getId());
        run.setRevisionId(revision.getId());
        run.setWorkspaceId(workspace);
        run.setState("running");
        run.setTriggeredBy("acceptance");
        run.setStartedAt(LocalDateTime.now());
        run.setCreateTime(LocalDateTime.now());
        run.setRuntimeVersion("dag-v2");
        run.setCurrentReworkNo(0);
        run.setDeleted(0);
        runs.insert(run);
        return run.getId();
    }

    private JsonNode awaitClaim(String runnerToken) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<String> response = rest.exchange("/api/v1/runners/protocol/claim",
                    HttpMethod.POST, new HttpEntity<>(runnerHeaders(runnerToken)), String.class);
            if (response.getStatusCode() == HttpStatus.OK) {
                return data(response);
            }
            assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode(), response.getBody());
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("runner never claimed a task");
    }

    private boolean storedOnlyAsHash(String plaintext) {
        List<WorkflowRunnerEntity> all = runners.selectList(new QueryWrapper<>());
        for (WorkflowRunnerEntity runner : all) {
            if (plaintext.equals(runner.getTokenHash())) return false;
        }
        return true;
    }

    private ResponseEntity<String> protocolPost(String path, String runnerToken, Map<String, ?> body) {
        HttpHeaders headers = runnerHeaders(runnerToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            return rest.exchange(path, HttpMethod.POST,
                    new HttpEntity<>(json.writeValueAsString(body), headers), String.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpHeaders runnerHeaders(String runnerToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Runner-Token", runnerToken);
        return headers;
    }

    private ResponseEntity<String> post(String path, String token, long workspaceId, Map<String, ?> body) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) headers.setBearerAuth(token);
        headers.set("X-Workspace-Id", String.valueOf(workspaceId));
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            return rest.exchange(path, HttpMethod.POST,
                    new HttpEntity<>(json.writeValueAsString(body), headers), String.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode data(ResponseEntity<String> response) {
        assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
        try {
            JsonNode body = json.readTree(response.getBody());
            assertFalse(body.hasNonNull("code") && body.get("code").asInt() != 200, response.getBody());
            return body.get("data");
        } catch (Exception e) {
            throw new IllegalStateException("non-JSON response: " + response.getBody(), e);
        }
    }

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
