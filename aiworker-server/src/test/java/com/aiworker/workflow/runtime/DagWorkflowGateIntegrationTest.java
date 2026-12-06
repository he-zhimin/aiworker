package com.aiworker.workflow.runtime;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.aiworkerApplication;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_gate_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import({StubAgentInvokerConfig.class, StubGateCommandExecutorConfig.class})
class DagWorkflowGateIntegrationTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowEventService events;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired AgentMapper agents;
    @Autowired AgentQualityGateService gateService;
    @Autowired StubAgentInvoker invoker;
    @Autowired StubGateCommandExecutor gateExecutor;

    @BeforeEach
    void setUp() {
        invoker.reset();
        gateExecutor.reset();
    }

    @Test
    void commandGateFailureFailsRun() {
        long ws = 101L;
        agent("builder", ws);
        gate("builder", ws, "fail", "npm test");
        gateExecutor.alwaysFail("npm test");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder"),
                new WorkflowRunRequest(1101L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        assertNotNull(result.errorMessage());
        assertTrue(result.errorMessage().contains("gate failed"));
        assertTrue(result.errorMessage().contains("builder-gate"));
        assertEquals(1, invoker.invocationCount("builder"));
    }

    @Test
    void loopGateRerunsSameNodeUpToMaxReworks() {
        long ws = 102L;
        agent("builder", ws);
        gate("builder", ws, "loop", "npm test");
        gateExecutor.alwaysFail("npm test");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(loopGraph(),
                new WorkflowRunRequest(1102L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        assertTrue(result.errorMessage().contains("reworks_exhausted"));
        assertTrue(result.errorMessage().contains("builder"));
        assertEquals(2, invoker.invocationCount("builder"));
        assertEquals(2, gateExecutor.invocationCount("npm test"));
        assertEquals(1, runs.selectById(result.runId()).getCurrentReworkNo());
    }

    @Test
    void rejectGateRerunsFromRejectToAndSkipsUnaffected() {
        long ws = 103L;
        agent("prep", ws);
        agent("builder", ws);
        agent("shipper", ws);
        agent("side", ws);
        gate("shipper", ws, "reject", "npm test");
        gateExecutor.failThenPass("npm test");
        invoker.respond("prep", "prepared");
        invoker.respond("builder", "built");
        invoker.respond("shipper", "shipped");
        invoker.respond("side", "sided");

        WorkflowRunResult result = router.run(rejectGraph(),
                new WorkflowRunRequest(1103L, 1L, ws, "test", Map.of()));

        assertEquals("succeeded", result.state());
        assertEquals(2, invoker.invocationCount("prep"));
        assertEquals(2, invoker.invocationCount("builder"));
        assertEquals(2, invoker.invocationCount("shipper"));
        assertEquals(1, invoker.invocationCount("side"));
        assertEquals(1, runs.selectById(result.runId()).getCurrentReworkNo());
    }

    @Test
    void noGateDefinitionKeepsExistingBehavior() {
        long ws = 104L;
        agent("builder", ws);
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder"),
                new WorkflowRunRequest(1104L, 1L, ws, "test", Map.of()));

        assertEquals("succeeded", result.state());
        assertEquals(1, invoker.invocationCount("builder"));
        assertEquals(0, gateExecutor.invocationCount("npm test"));
    }

    @Test
    void gateEventsAreAppendedInOrder() {
        long ws = 105L;
        agent("builder", ws);
        gate("builder", ws, "loop", "npm test");
        gateExecutor.failThenPass("npm test");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(loopGraph(),
                new WorkflowRunRequest(1105L, 1L, ws, "test", Map.of()));
        assertEquals("succeeded", result.state());

        List<WorkflowEvent> log = events.list(result.runId(), ws);
        List<String> types = log.stream().map(WorkflowEvent::eventType).toList();
        int failedAt = types.indexOf("gate_failed");
        int loopAt = types.indexOf("gate_loop");
        int passedAt = types.indexOf("gate_passed");
        assertTrue(failedAt >= 0, "gate_failed missing: " + types);
        assertTrue(loopAt > failedAt, "gate_loop must follow gate_failed: " + types);
        assertTrue(passedAt > loopAt, "gate_passed must follow the rework: " + types);
        assertTrue(log.stream().anyMatch(event -> "node_started".equals(event.eventType())
                && event.nodeName().equals("builder")
                && Integer.valueOf(1).equals(event.payload().get("rework"))));
    }

    private WorkflowGraph singleNodeGraph(String agentName) {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"%s","mode":{"type":"agent"},"agentName":"%s"}],
                 "edges":[]}
                """.formatted(agentName, agentName));
    }

    private WorkflowGraph loopGraph() {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"builder","mode":{"type":"agent"},"agentName":"builder","maxReworks":1}],
                 "edges":[]}
                """);
    }

    private WorkflowGraph rejectGraph() {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"prep","mode":{"type":"agent"},"agentName":"prep"},
                  {"name":"builder","mode":{"type":"agent"},"agentName":"builder"},
                  {"name":"shipper","mode":{"type":"agent"},"agentName":"shipper","maxReworks":1,
                    "rejectTo":"prep","reworkPolicy":"targeted_fix"},
                  {"name":"side","mode":{"type":"agent"},"agentName":"side"}],
                 "edges":[{"from":"prep","to":"builder","kind":"success"},
                          {"from":"builder","to":"shipper","kind":"success"}]}
                """);
    }

    private long agent(String name, long workspaceId) {
        AgentEntity agent = new AgentEntity();
        agent.setName(name);
        agent.setAgentType("react");
        agent.setWorkspaceId(workspaceId);
        agent.setEnabled(true);
        agents.insert(agent);
        return agent.getId();
    }

    private void gate(String agentName, long workspaceId, String onFailure, String command) {
        long agentId = agents.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AgentEntity>()
                        .eq(AgentEntity::getName, agentName)
                        .eq(AgentEntity::getWorkspaceId, workspaceId))
                .stream().findFirst().map(AgentEntity::getId).orElseThrow();
        gateService.create(agentId, workspaceId, new AgentQualityGateService.GateDefinition(
                agentName + "-gate", "command", "after_execution", onFailure, "run", command, 60, true, 0));
    }
}
