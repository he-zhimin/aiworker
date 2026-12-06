package com.aiworker.workflow.runtime;

import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end acceptance for {@code mode.type=team} nodes: the DAG runtime must
 * persist the aggregated team result, retry on failure without reusing a
 * dispatch key, surface actionable timeouts, and record auditable events.
 */
@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(DagWorkflowTeamNodeIntegrationTest.StubTeamPortConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_team_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.workflow.trigger.async-dispatch=false"
})
class DagWorkflowTeamNodeIntegrationTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowEventService events;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowDagAttemptMapper attempts;
    @Autowired StubTeamWorkflowPort teamPort;

    @BeforeEach
    void setUp() {
        teamPort.reset();
    }

    @Test
    void teamNodeSucceedsAndPersistsAuditedOutput() {
        long ws = 401L;
        WorkflowRunResult result = router.run(graph(teamGraph(7L, "build", null)),
                new WorkflowRunRequest(2101L, 1L, ws, "test", Map.of()));

        assertEquals("succeeded", result.state(), result.errorMessage());
        assertEquals(1, teamPort.calls.size());
        StubTeamWorkflowPort.Call call = teamPort.calls.get(0);
        assertEquals(7L, call.teamId());
        assertEquals(ws, call.workspaceId());
        assertEquals("build", call.prompt());

        WorkflowRunStepEntity row = onlyRow(result.runId());
        assertEquals("TEAM", row.getNodeKind());
        assertEquals("succeeded", row.getState());
        assertNotNull(row.getOutputRef(), "team node output must be persisted as a payload");
        assertTrue(events.list(result.runId(), ws).stream()
                .anyMatch(event -> "node_started".equals(event.eventType())));
        assertTrue(events.list(result.runId(), ws).stream()
                .anyMatch(event -> "node_succeeded".equals(event.eventType())));
    }

    @Test
    void teamNodeRetryRunsOncePerAttemptWithoutDuplicateDispatch() {
        long ws = 402L;
        teamPort.failNext("transient team failure");

        WorkflowRunResult result = router.run(graph(teamGraph(7L, "build", 2)),
                new WorkflowRunRequest(2102L, 1L, ws, "test", Map.of()));

        assertEquals("succeeded", result.state(), result.errorMessage());
        assertEquals(2, teamPort.calls.size());
        assertNotEquals(teamPort.calls.get(0).dispatchKey(), teamPort.calls.get(1).dispatchKey());
        assertEquals(2, teamPort.calls.stream().map(StubTeamWorkflowPort.Call::dispatchKey).distinct().count());

        List<WorkflowDagAttemptEntity> rows = attempts.selectList(
                new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                        .eq(WorkflowDagAttemptEntity::getRunId, result.runId())
                        .orderByAsc(WorkflowDagAttemptEntity::getAttemptNo));
        assertEquals(2, rows.size());
        assertEquals("failed", rows.get(0).getState());
        assertEquals("completed", rows.get(1).getState());
    }

    @Test
    void teamNodeTimeoutFailsRunWithActionableMessage() {
        long ws = 403L;
        teamPort.failNext("team node timed out: teamId=7, timeoutSecs=1, taskIds=[100]");

        WorkflowRunResult result = router.run(graph(teamGraph(7L, "build", null)),
                new WorkflowRunRequest(2103L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        assertTrue(result.errorMessage().contains("teamId=7"));
        assertTrue(result.errorMessage().contains("taskIds=[100]"));
        assertTrue(events.list(result.runId(), ws).stream()
                .anyMatch(event -> "node_failed".equals(event.eventType())));
    }

    @Test
    void crossWorkspaceTeamFailsRunWithActionableMessage() {
        long ws = 404L;
        teamPort.failNext("team not found or not active: teamId=7, workspaceId=999");

        WorkflowRunResult result = router.run(graph(teamGraph(7L, "build", null)),
                new WorkflowRunRequest(2104L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        assertTrue(result.errorMessage().contains("teamId=7"));
        assertTrue(result.errorMessage().contains("workspaceId=999"));
    }

    private String teamGraph(long teamId, String prompt, Integer maxAttempts) {
        String attemptsField = maxAttempts == null ? "" : ",\"maxAttempts\":" + maxAttempts;
        return """
                {"schemaVersion":"2.0","steps":[
                  {"name":"team-node","mode":{"type":"team","teamId":%d},
                   "promptTemplate":"%s"%s}],
                 "edges":[]}
                """.formatted(teamId, prompt, attemptsField);
    }

    private WorkflowGraph graph(String json) {
        return parser.parse(json);
    }

    private WorkflowRunStepEntity onlyRow(long runId) {
        List<WorkflowRunStepEntity> rows = steps.selectList(new LambdaQueryWrapper<WorkflowRunStepEntity>()
                .eq(WorkflowRunStepEntity::getRunId, runId));
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    @TestConfiguration
    static class StubTeamPortConfig {
        @Bean
        @Primary
        StubTeamWorkflowPort stubTeamWorkflowPort() {
            return new StubTeamWorkflowPort();
        }
    }

    static class StubTeamWorkflowPort implements TeamWorkflowPort {
        final List<Call> calls = new CopyOnWriteArrayList<>();
        private final List<RuntimeException> failures = new CopyOnWriteArrayList<>();

        void reset() {
            calls.clear();
            failures.clear();
        }

        void failNext(String message) {
            failures.add(new IllegalStateException(message));
        }

        @Override
        public TeamNodeResult run(long teamId, long workspaceId, String prompt, String parentRunId,
                                  int timeoutSecs, DagExecution execution) {
            calls.add(new Call(teamId, workspaceId, prompt, parentRunId, timeoutSecs,
                    execution.dispatchKey(), execution.attemptNo(), execution.reworkNo()));
            if (!failures.isEmpty()) throw failures.remove(0);
            return new TeamNodeResult("team result", Map.of("taskCount", 1));
        }

        record Call(long teamId, long workspaceId, String prompt, String parentRunId,
                    int timeoutSecs, String dispatchKey, long attemptNo, long reworkNo) {
        }
    }
}
