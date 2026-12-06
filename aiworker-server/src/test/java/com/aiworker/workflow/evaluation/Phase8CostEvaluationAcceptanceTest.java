package com.aiworker.workflow.evaluation;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.aiworkerApplication;
import com.aiworker.audit.model.AuditEventEntity;
import com.aiworker.audit.repository.AuditEventMapper;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.cost.PriceVersionDraft;
import com.aiworker.cost.PriceVersionService;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowMapper;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 8 acceptance: priced and unpriced cost roll-ups, the six-block run
 * evaluation with a generated suggestion, suggestion apply/rollback as
 * immutable revisions plus audits, and tenant/auth fences on the HTTP surface.
 */
@SpringBootTest(classes = aiworkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.flyway.enabled=true",
                "spring.flyway.locations=classpath:db/migration/h2"
        })
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:p8_acceptance_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "aiworker.jwt.secret=phase8-acceptance-secret-0123456789",
        "aiworker.feature-flag.refresh-ms=999999",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000"
})
class Phase8CostEvaluationAcceptanceTest {

    private static final long WORKSPACE = 1L;

    @Autowired TestRestTemplate rest;
    @Autowired AuthService authService;
    @Autowired AgentMapper agents;
    @Autowired WorkflowMapper workflows;
    @Autowired WorkflowRevisionMapper revisions;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowDagAttemptMapper attempts;
    @Autowired RunTelemetryMapper telemetry;
    @Autowired PriceVersionService prices;
    @Autowired AuditEventMapper audits;
    @Autowired ObjectMapper json;

    private String adminToken;

    @BeforeEach
    void setUp() {
        UserEntity admin = authService.findByUsername("admin");
        assertNotNull(admin, "seeded admin user is required");
        adminToken = authService.generateToken(admin);
    }

    @Test
    void pricedLlmRunRollsUpEstimatedCost() {
        String tag = tag();
        Seed seed = seedWorkflowAndRun(tag, true);
        price(tag, "2.00", "8.00");
        llm(seed.run().getId(), "p8-provider-" + tag, "p8-model-" + tag, 1_000_000, 500_000);

        JsonNode cost = data(get("/api/v1/cost/runs/" + seed.run().getId()));

        assertEquals("estimated", cost.get("costStatus").asText());
        assertEquals(0, new BigDecimal("6.00").compareTo(cost.get("totalAmount").decimalValue()));
        assertEquals(1_000_000L, cost.get("promptTokens").asLong());
        assertEquals(500_000L, cost.get("completionTokens").asLong());
        assertEquals(0L, cost.get("unpricedTokens").asLong());
    }

    @Test
    void unpricedLlmRunRollsUpUnknownNeverZero() {
        String tag = tag();
        Seed seed = seedWorkflowAndRun(tag, true);
        llm(seed.run().getId(), "p8-unpriced-" + tag, "p8-missing-" + tag, 1_000, 500);

        JsonNode cost = data(get("/api/v1/cost/runs/" + seed.run().getId()));

        assertEquals("unknown", cost.get("costStatus").asText());
        assertTrue(cost.get("totalAmount") == null || cost.get("totalAmount").isNull());
        assertEquals(1_500L, cost.get("unpricedTokens").asLong());
    }

    @Test
    void evaluateReturnsSixMetricBlocksAndSuggestion() {
        String tag = tag();
        Seed seed = seedWorkflowAndRun(tag, true);
        pricedLlmAndRetry(seed, tag);

        JsonNode data = data(post("/api/v1/workflows/runs/" + seed.run().getId() + "/evaluate",
                adminToken, WORKSPACE));

        JsonNode evaluation = data.get("evaluation");
        assertTrue(evaluation.get("overallScore").decimalValue().signum() >= 0);
        String metricsJson = evaluation.get("metricsJson").asText();
        for (String block : List.of("controlFlow", "duration", "toolWaste", "tokenEfficiency",
                "errorRecovery", "deliveryCompleteness")) {
            assertTrue(metricsJson.contains("\"" + block + "\""), "missing metric block " + block
                    + " in " + metricsJson);
        }
        JsonNode suggestions = data.get("suggestions");
        assertTrue(suggestions.size() >= 1);
        boolean retrySuggestion = false;
        for (JsonNode suggestion : suggestions) {
            if ("NODE_POLICY_UPDATE".equals(suggestion.get("type").asText())) {
                retrySuggestion = true;
            }
        }
        assertTrue(retrySuggestion, "expected a retry-driven NODE_POLICY_UPDATE: " + suggestions);
    }

    @Test
    void applyAndRollbackSuggestionPublishRevisionsAndAudits() {
        String tag = tag();
        Seed seed = seedWorkflowAndRun(tag, true);
        pricedLlmAndRetry(seed, tag);
        JsonNode evaluated = data(post("/api/v1/workflows/runs/" + seed.run().getId() + "/evaluate",
                adminToken, WORKSPACE));
        long suggestionId = -1;
        for (JsonNode suggestion : evaluated.get("suggestions")) {
            if ("NODE_POLICY_UPDATE".equals(suggestion.get("type").asText())) {
                suggestionId = suggestion.get("id").asLong();
            }
        }
        assertTrue(suggestionId > 0, "no NODE_POLICY_UPDATE suggestion: " + evaluated);

        JsonNode applied = data(post("/api/v1/suggestions/" + suggestionId + "/apply",
                adminToken, WORKSPACE));
        assertEquals("applied", applied.get("status").asText());
        assertTrue(applied.get("appliedRevisionId").asLong() > 0);

        List<WorkflowRevisionEntity> afterApply = revisions.selectList(
                new LambdaQueryWrapper<WorkflowRevisionEntity>()
                        .eq(WorkflowRevisionEntity::getWorkflowId, seed.workflow().getId())
                        .orderByAsc(WorkflowRevisionEntity::getRevision));
        assertEquals(2, afterApply.size());
        assertEquals(4, maxAttempts(afterApply.get(1).getGraphJson()));
        WorkflowEntity reloaded = workflows.selectById(seed.workflow().getId());
        assertEquals(afterApply.get(1).getId(), reloaded.getLatestRevisionId());
        awaitAudit("workflow.suggestion.applied", String.valueOf(suggestionId));

        JsonNode rolledBack = data(post("/api/v1/suggestions/" + suggestionId + "/rollback",
                adminToken, WORKSPACE));
        assertEquals("rolled_back", rolledBack.get("status").asText());

        List<WorkflowRevisionEntity> afterRollback = revisions.selectList(
                new LambdaQueryWrapper<WorkflowRevisionEntity>()
                        .eq(WorkflowRevisionEntity::getWorkflowId, seed.workflow().getId())
                        .orderByAsc(WorkflowRevisionEntity::getRevision));
        assertEquals(3, afterRollback.size());
        assertEquals(2, maxAttempts(afterRollback.get(2).getGraphJson()));
        assertEquals(afterRollback.get(2).getId(),
                workflows.selectById(seed.workflow().getId()).getLatestRevisionId());
        awaitAudit("workflow.suggestion.rolled_back", String.valueOf(suggestionId));
    }

    @Test
    void foreignWorkspaceIs404AndAnonymousIs401() {
        String tag = tag();
        Seed seed = seedWorkflowAndRun(tag, false);

        ResponseEntity<String> foreign = post("/api/v1/workflows/runs/" + seed.run().getId() + "/evaluate",
                adminToken, 2L);
        assertEquals(HttpStatus.NOT_FOUND, foreign.getStatusCode(), foreign.getBody());
        assertTrue(foreign.getBody().contains("run not found: " + seed.run().getId()), foreign.getBody());

        ResponseEntity<String> anonymous = post("/api/v1/workflows/runs/" + seed.run().getId()
                + "/evaluate", null, WORKSPACE);
        assertEquals(HttpStatus.UNAUTHORIZED, anonymous.getStatusCode(), anonymous.getBody());
    }

    private Seed seedWorkflowAndRun(String tag, boolean withLlmOwnership) {
        AgentEntity agent = new AgentEntity();
        agent.setName("p8-agent-" + tag);
        agent.setDescription("phase8 acceptance agent");
        agent.setAgentType("react");
        agent.setSystemPrompt("");
        agent.setMaxIterations(10);
        agent.setEnabled(true);
        agent.setWorkspaceId(WORKSPACE);
        agents.insert(agent);

        WorkflowEntity workflow = new WorkflowEntity();
        workflow.setWorkspaceId(WORKSPACE);
        workflow.setName("p8-workflow-" + tag);
        workflow.setDescription("phase8 acceptance workflow");
        workflow.setEnabled(true);
        workflow.setCreatedBy(0L);
        workflow.setDeleted(0);
        workflow.setCreateTime(LocalDateTime.now());
        workflow.setUpdateTime(LocalDateTime.now());
        workflows.insert(workflow);

        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setWorkflowId(workflow.getId());
        revision.setRevision(1);
        revision.setGraphJson(graph(agent.getId(), agent.getName()));
        revision.setSchemaVersion("2.0");
        revision.setPublishedBy(0L);
        revisions.insert(revision);
        workflow.setLatestRevisionId(revision.getId());
        workflows.updateById(workflow);

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setWorkflowId(workflow.getId());
        run.setRevisionId(revision.getId());
        run.setWorkspaceId(WORKSPACE);
        run.setState("succeeded");
        run.setTriggeredBy("acceptance");
        run.setStartedAt(LocalDateTime.now().minusMinutes(1));
        run.setCompletedAt(LocalDateTime.now());
        run.setCreateTime(LocalDateTime.now());
        run.setCurrentReworkNo(0);
        run.setDeleted(0);
        runs.insert(run);

        if (withLlmOwnership) {
            WorkflowRunStepEntity step = new WorkflowRunStepEntity();
            step.setRunId(run.getId());
            step.setStepIndex(0);
            step.setIterationIndex(0);
            step.setStepName("build");
            step.setAgentId(agent.getId());
            step.setState("succeeded");
            step.setDurationMs(1000L);
            step.setTokenInput(1000);
            step.setTokenOutput(500);
            step.setAttemptNo(3);
            step.setReworkNo(0);
            step.setGeneration(0L);
            steps.insert(step);

            WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
            attempt.setRunId(run.getId());
            attempt.setWorkspaceId(WORKSPACE);
            attempt.setNodeName("build");
            attempt.setAttemptNo(3);
            attempt.setReworkNo(0);
            attempt.setDispatchKey("acceptance-" + tag);
            attempt.setState("succeeded");
            attempt.setGeneration(0L);
            attempt.setCreatedAt(Instant.now());
            attempt.setCompletedAt(Instant.now());
            attempts.insert(attempt);
        }
        return new Seed(workflow, revision, run);
    }

    private void pricedLlmAndRetry(Seed seed, String tag) {
        price(tag, "2.00", "8.00");
        llm(seed.run().getId(), "p8-provider-" + tag, "p8-model-" + tag, 1_000_000, 500_000);
    }

    private void price(String tag, String input, String output) {
        prices.create(new PriceVersionDraft("p8-provider-" + tag, "p8-model-" + tag, "CNY",
                new BigDecimal(input), new BigDecimal(output), BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, Instant.now().minusSeconds(3600), null, true,
                "phase8 acceptance price"));
    }

    private void llm(long runId, String provider, String model, long prompt, long completion) {
        RunTelemetryEntity row = new RunTelemetryEntity();
        row.setWorkspaceId(WORKSPACE);
        row.setRunId(runId);
        row.setCategory(TelemetryCategory.LLM);
        row.setNodeName("build");
        row.setProvider(provider);
        row.setModel(model);
        row.setPromptTokens(prompt);
        row.setCompletionTokens(completion);
        row.setCacheReadTokens(0L);
        row.setCacheWriteTokens(0L);
        row.setReasoningTokens(0L);
        row.setDurationMs(1000L);
        row.setQueueWaitMs(0L);
        row.setState("succeeded");
        row.setCreateTime(Instant.now());
        telemetry.insert(row);
    }

    private static String graph(long agentId, String agentName) {
        return "{\"schemaVersion\":\"2.0\",\"steps\":["
                + "{\"name\":\"build\",\"agentId\":" + agentId
                + ",\"agentName\":\"" + agentName + "\",\"mode\":{\"type\":\"agent\"},"
                + "\"maxAttempts\":2,\"promptTemplate\":\"build it\"},"
                + "{\"name\":\"review\",\"agentId\":" + agentId
                + ",\"agentName\":\"" + agentName + "\",\"mode\":{\"type\":\"agent\"},"
                + "\"maxAttempts\":1,\"promptTemplate\":\"review it\"}],"
                + "\"edges\":[{\"from\":\"build\",\"to\":\"review\",\"kind\":\"success\"}]}";
    }

    private int maxAttempts(String graphJson) {
        try {
            return json.readTree(graphJson).get("steps").get(0).get("maxAttempts").asInt();
        } catch (Exception e) {
            throw new IllegalStateException("unparseable revision graph: " + graphJson, e);
        }
    }

    private ResponseEntity<String> get(String path) {
        return rest.exchange(path, HttpMethod.GET,
                new HttpEntity<>(headers(adminToken, WORKSPACE)), String.class);
    }

    private ResponseEntity<String> post(String path, String token, long workspaceId) {
        return rest.exchange(path, HttpMethod.POST,
                new HttpEntity<>(headers(token, workspaceId)), String.class);
    }

    private HttpHeaders headers(String token, long workspaceId) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        headers.set("X-Workspace-Id", String.valueOf(workspaceId));
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private JsonNode data(ResponseEntity<String> response) {
        assertEquals(HttpStatus.OK, response.getStatusCode(), response.getBody());
        try {
            JsonNode body = json.readTree(response.getBody());
            assertFalse(body.hasNonNull("code") && body.get("code").asInt() != 200,
                    response.getBody());
            return body.get("data");
        } catch (Exception e) {
            throw new IllegalStateException("non-JSON response: " + response.getBody(), e);
        }
    }

    private void awaitAudit(String action, String resourceId) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            List<AuditEventEntity> rows = audits.selectList(new LambdaQueryWrapper<AuditEventEntity>()
                    .eq(AuditEventEntity::getAction, action)
                    .eq(AuditEventEntity::getResourceId, resourceId));
            if (!rows.isEmpty()) return;
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new AssertionError("audit row not found: action=" + action + ", resourceId=" + resourceId);
    }

    private static String tag() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record Seed(WorkflowEntity workflow, WorkflowRevisionEntity revision, WorkflowRunEntity run) {
    }
}
