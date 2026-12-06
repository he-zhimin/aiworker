package com.aiworker.workflow.runtime;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.aiworkerApplication;
import com.aiworker.hook.event.WorkflowGateEvent;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_publish_gate_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        // The lease heartbeat ticks every lease/3 (10s at the 30s default) and
        // interrupts the executing thread when a renew throws. Under
        // full-suite load that can abort a healthy run, so keep the heartbeat
        // from firing while this test runs.
        "aiworker.workflow.dag-runtime.lease-seconds=300",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import({StubAgentInvokerConfig.class, StubGateCommandExecutorConfig.class,
        DagWorkflowPublishGateIntegrationTest.GateHookRecorderConfig.class})
class DagWorkflowPublishGateIntegrationTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowResumer resumer;
    @Autowired WorkflowEventService events;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;
    @Autowired AgentMapper agents;
    @Autowired AgentQualityGateService gateService;
    @Autowired StubAgentInvoker invoker;
    @Autowired StubGateCommandExecutor gateExecutor;
    @Autowired GateHookRecorder hooks;

    @BeforeEach
    void setUp() {
        invoker.reset();
        gateExecutor.reset();
        hooks.reset();
    }

    @Test
    void publishGateFailureBlocksRunCompletion() {
        long ws = 301L;
        long agentId = agent("builder", ws);
        publishGate(agentId, ws, "builder-publish", "command", "fail", "npm test");
        gateExecutor.alwaysFail("npm test");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder", agentId),
                new WorkflowRunRequest(1301L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        assertTrue(result.errorMessage().contains("gate failed"));
        assertTrue(result.errorMessage().contains("builder-publish"));
        assertEquals(1, invoker.invocationCount("builder"));
    }

    @Test
    void publishGateRunsOnlyForExecutedAgents() {
        long ws = 302L;
        long usedId = agent("builder", ws);
        long unusedId = agent("unused", ws);
        publishGate(unusedId, ws, "unused-publish", "command", "fail", "unused-check");
        gateExecutor.alwaysFail("unused-check");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder", usedId),
                new WorkflowRunRequest(1302L, 1L, ws, "test", Map.of()));

        assertEquals("succeeded", result.state());
        assertEquals(0, gateExecutor.invocationCount("unused-check"));
    }

    @Test
    void manualPublishGatePausesBeforeCompletion() {
        long ws = 303L;
        long agentId = agent("builder", ws);
        publishGate(agentId, ws, "builder-publish", "manual", "loop", null);
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder", agentId),
                new WorkflowRunRequest(1303L, 1L, ws, "test", Map.of()));

        assertEquals("paused", result.state());
        WorkflowRunPauseEntity pause = openPause(result.runId());
        assertEquals("await_gate_publish", pause.getPauseKind());
        WorkflowRunStepEntity anchor = steps.selectById(pause.getStepId());
        assertEquals("succeeded", anchor.getState());
        assertEquals("builder", anchor.getStepName());
        assertEquals(1, invoker.invocationCount("builder"));
    }

    @Test
    void approvedPublishGateFinishesRun() {
        long ws = 304L;
        long agentId = agent("builder", ws);
        publishGate(agentId, ws, "builder-publish", "manual", "loop", null);
        invoker.respond("builder", "built");
        WorkflowGraph graph = singleNodeGraph("builder", agentId);

        WorkflowRunResult initial = router.run(graph,
                new WorkflowRunRequest(1304L, 1L, ws, "test", Map.of()));
        assertEquals("paused", initial.state());

        WorkflowResumer.Outcome approved = resumer.resume(graph,
                openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, approved.kind());
        assertEquals("succeeded", approved.finalResult().state());
        assertEquals(1, invoker.invocationCount("builder"));
        assertTrue(events.list(initial.runId(), ws).stream()
                .anyMatch(event -> "gate_approved".equals(event.eventType())
                        && "before_publish".equals(event.payload().get("gateStage"))));
    }

    @Test
    void gateFailureEmitsAuditAndHookEvent() {
        long ws = 305L;
        long agentId = agent("builder", ws);
        publishGate(agentId, ws, "builder-publish", "command", "fail", "npm test");
        gateExecutor.alwaysFail("npm test");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder", agentId),
                new WorkflowRunRequest(1305L, 1L, ws, "test", Map.of()));

        assertEquals("failed", result.state());
        WorkflowEvent audit = events.list(result.runId(), ws).stream()
                .filter(event -> "gate_failed".equals(event.eventType()))
                .findFirst().orElseThrow();
        assertEquals("before_publish", audit.payload().get("gateStage"));
        assertEquals("builder-publish", audit.payload().get("gateName"));
        // Audit payloads round-trip through JSON, where the global Long->String serializer applies.
        assertEquals(String.valueOf(agentId), String.valueOf(audit.payload().get("agentId")));
        assertTrue(hooks.events.stream().anyMatch(event ->
                event.type().equals("workflow:gate_failed")
                        && event.runId() == result.runId()
                        && "builder-publish".equals(event.gateName())));
    }

    @Test
    void rejectedLoopPublishGateRerunsAnchoredNode() {
        long ws = 306L;
        long agentId = agent("builder", ws);
        publishGate(agentId, ws, "builder-publish", "manual", "loop", null);
        invoker.respond("builder", "built");
        WorkflowGraph graph = singleNodeGraph("builder", agentId);

        WorkflowRunResult initial = router.run(graph,
                new WorkflowRunRequest(1306L, 1L, ws, "test", Map.of()));
        assertEquals("paused", initial.state());

        WorkflowResumer.Outcome rejected = resumer.resume(graph,
                openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, rejected.kind());
        assertEquals("paused", rejected.finalResult().state());
        assertEquals(2, invoker.invocationCount("builder"));
        assertEquals(1, runs.selectById(initial.runId()).getCurrentReworkNo());
        assertEquals("await_gate_publish", openPause(initial.runId()).getPauseKind());
    }

    private WorkflowGraph singleNodeGraph(String agentName, long agentId) {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"%s","mode":{"type":"agent"},"agentId":%d,"agentName":"%s"}],
                 "edges":[]}
                """.formatted(agentName, agentId, agentName));
    }

    private WorkflowRunPauseEntity openPause(long runId) {
        List<WorkflowRunPauseEntity> open = pauses.selectList(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .isNull(WorkflowRunPauseEntity::getResumedAt)
                .orderByDesc(WorkflowRunPauseEntity::getId));
        assertFalse(open.isEmpty(), "expected an open pause for run " + runId);
        return open.get(0);
    }

    private long agent(String name, long workspaceId) {
        AgentEntity agent = new AgentEntity();
        agent.setName(name);
        agent.setAgentType("react");
        agent.setWorkspaceId(workspaceId);
        agent.setEnabled(true);
        agents.insert(agent);
        invoker.register(name, agent.getId());
        return agent.getId();
    }

    private void publishGate(long agentId, long workspaceId, String name, String mode,
                             String onFailure, String command) {
        gateService.create(agentId, workspaceId, new AgentQualityGateService.GateDefinition(
                name, mode, "before_publish", onFailure, "run", command, 60, true, 0));
    }

    @TestConfiguration
    static class GateHookRecorderConfig {
        @Bean
        GateHookRecorder gateHookRecorder() {
            return new GateHookRecorder();
        }
    }

    static class GateHookRecorder {
        final List<WorkflowGateEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        void onGateEvent(WorkflowGateEvent event) {
            events.add(event);
        }

        void reset() {
            events.clear();
        }
    }
}
