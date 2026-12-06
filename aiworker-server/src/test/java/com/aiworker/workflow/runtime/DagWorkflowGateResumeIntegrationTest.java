package com.aiworker.workflow.runtime;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.aiworkerApplication;
import com.aiworker.common.result.R;
import com.aiworker.workflow.api.WorkflowResumeController;
import com.aiworker.workflow.compiler.WorkflowAclPort;
import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunPauseEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunPauseMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.aiworker.workflow.service.WorkflowService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = aiworkerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:dag_gate_resume_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key", "spring.main.web-application-type=none",
        "aiworker.workflow.dag-runtime.enabled=true",
        "aiworker.workflow.dag-runtime.recovery-initial-delay-ms=3600000",
        "aiworker.workflow.trigger.async-dispatch=false"
})
@Import({StubAgentInvokerConfig.class, DagWorkflowGateResumeIntegrationTest.PermissiveAclConfig.class})
class DagWorkflowGateResumeIntegrationTest {

    @Autowired WorkflowRunner router;
    @Autowired WorkflowResumer resumer;
    @Autowired WorkflowResumeController controller;
    @Autowired WorkflowEventService events;
    @Autowired WorkflowParser parser;
    @Autowired WorkflowRunMapper runs;
    @Autowired WorkflowRunStepMapper steps;
    @Autowired WorkflowRunPauseMapper pauses;
    @Autowired AgentMapper agents;
    @Autowired AgentQualityGateService gateService;
    @Autowired WorkflowService workflowService;
    @Autowired StubAgentInvoker invoker;

    @BeforeEach
    void setUp() {
        invoker.reset();
    }

    @Test
    void manualGatePausesAfterNodeSuccess() {
        long ws = 201L;
        agent("builder", ws);
        manualGate("builder", ws, "loop");
        invoker.respond("builder", "built");

        WorkflowRunResult result = router.run(singleNodeGraph("builder"),
                new WorkflowRunRequest(1201L, 1L, ws, "test", Map.of()));

        assertEquals("paused", result.state());
        WorkflowRunPauseEntity pause = openPause(result.runId());
        assertEquals("await_gate", pause.getPauseKind());
        assertNotNull(pause.getGateId());
        assertEquals("builder-gate", pause.getGateName());
        WorkflowRunStepEntity anchor = steps.selectById(pause.getStepId());
        assertEquals("succeeded", anchor.getState());
        assertEquals("builder", anchor.getStepName());
        assertEquals(1, invoker.invocationCount("builder"));
        assertEquals("paused", runs.selectById(result.runId()).getState());
    }

    @Test
    void approvedGateResumesAndCompletes() {
        long ws = 202L;
        agent("builder", ws);
        agent("shipper", ws);
        manualGate("builder", ws, "loop");
        invoker.respond("builder", "built");
        invoker.respond("shipper", "shipped");

        WorkflowRunResult initial = router.run(twoNodeGraph(),
                new WorkflowRunRequest(1202L, 1L, ws, "test", Map.of()));
        assertEquals("paused", initial.state());

        WorkflowResumer.Outcome resumed = resumer.resume(twoNodeGraph(),
                openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.APPROVED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, resumed.kind());
        assertEquals("succeeded", resumed.finalResult().state());
        assertEquals(1, invoker.invocationCount("builder"));
        assertEquals(1, invoker.invocationCount("shipper"));
        assertEquals("approved", pauses.selectOne(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, initial.runId())).getResumeOutcome());
        assertTrue(events.list(initial.runId(), ws).stream()
                .anyMatch(event -> "gate_approved".equals(event.eventType())));
    }

    @Test
    void rejectedGateWithFailPolicyFailsRun() {
        long ws = 203L;
        agent("builder", ws);
        manualGate("builder", ws, "fail");
        invoker.respond("builder", "built");

        WorkflowRunResult initial = router.run(singleNodeGraph("builder"),
                new WorkflowRunRequest(1203L, 1L, ws, "test", Map.of()));
        assertEquals("paused", initial.state());

        WorkflowResumer.Outcome rejected = resumer.resume(singleNodeGraph("builder"),
                openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.FAILED, rejected.kind());
        assertTrue(rejected.errorMessage().contains("manual gate rejected"));
        assertTrue(rejected.errorMessage().contains("builder-gate"));
        assertEquals("failed", runs.selectById(initial.runId()).getState());
    }

    @Test
    void rejectedGateWithRejectPolicyRerunsFromRejectTo() {
        long ws = 204L;
        agent("prep", ws);
        agent("builder", ws);
        agent("shipper", ws);
        manualGate("shipper", ws, "reject");
        invoker.respond("prep", "prepared");
        invoker.respond("builder", "built");
        invoker.respond("shipper", "shipped");

        WorkflowGraph graph = rejectGraph();
        WorkflowRunResult initial = router.run(graph,
                new WorkflowRunRequest(1204L, 1L, ws, "test", Map.of()));
        assertEquals("paused", initial.state());

        WorkflowResumer.Outcome rejected = resumer.resume(graph,
                openPause(initial.runId()).getPauseToken(),
                WorkflowResumer.ResumeOutcome.REJECTED, null);

        assertEquals(WorkflowResumer.Outcome.Kind.CONTINUED, rejected.kind());
        assertEquals("paused", rejected.finalResult().state());
        assertEquals(2, invoker.invocationCount("prep"));
        assertEquals(2, invoker.invocationCount("builder"));
        assertEquals(2, invoker.invocationCount("shipper"));
        assertEquals(1, runs.selectById(initial.runId()).getCurrentReworkNo());
        WorkflowRunPauseEntity second = openPause(initial.runId());
        assertEquals(1, second.getReworkNo());
        assertEquals("await_gate", second.getPauseKind());
    }

    @Test
    void crossWorkspaceCannotResumeGate() {
        long ws = 205L;
        agent("gate-builder", ws);
        manualGate("gate-builder", ws, "loop");
        invoker.respond("gate-builder", "built");
        invoker.respond("gate-tail", "done");

        long runId = pausedPublishableRun(ws);
        WorkflowRunPauseEntity pause = openPause(runId);

        ResponseEntity<?> denied = controller.resume(runId,
                new WorkflowResumeController.ResumeRequest(pause.getPauseToken(), "approved", null),
                ws + 1);
        assertEquals(HttpStatus.NOT_FOUND, denied.getStatusCode());
        assertEquals("paused", runs.selectById(runId).getState());

        ResponseEntity<?> accepted = controller.resume(runId,
                new WorkflowResumeController.ResumeRequest(pause.getPauseToken(), "approved", null),
                ws);
        assertEquals(HttpStatus.OK, accepted.getStatusCode());
        @SuppressWarnings("unchecked")
        R<WorkflowResumeController.ResumeResponse> body =
                (R<WorkflowResumeController.ResumeResponse>) accepted.getBody();
        assertNotNull(body);
        assertEquals("succeeded", runs.selectById(runId).getState());
        assertEquals(1, invoker.invocationCount("gate-tail"));
    }

    private long pausedPublishableRun(long workspaceId) {
        WorkflowEntity wf = new WorkflowEntity();
        wf.setWorkspaceId(workspaceId);
        wf.setName("gate-resume-fixture-" + workspaceId + "-" + System.nanoTime());
        wf.setEnabled(true);
        wf = workflowService.create(wf);
        String graphJson = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"gate-builder","mode":{"type":"agent"},"agentName":"gate-builder"},
                  {"name":"gate-tail","mode":{"type":"agent"},"agentName":"gate-tail"}],
                 "edges":[{"from":"gate-builder","to":"gate-tail","kind":"success"}]}
                """;
        workflowService.saveDraft(wf.getId(), workspaceId, graphJson, 1L);
        WorkflowService.PublishOutcome pub = workflowService.publish(wf.getId(), workspaceId, 1L, "fixture v2");
        WorkflowRunResult result = router.run(parser.parse(graphJson),
                new WorkflowRunRequest(wf.getId(), pub.revision().getId(), workspaceId, "manual", Map.of()));
        assertEquals("paused", result.state());
        return result.runId();
    }

    private WorkflowRunPauseEntity openPause(long runId) {
        List<WorkflowRunPauseEntity> open = pauses.selectList(new LambdaQueryWrapper<WorkflowRunPauseEntity>()
                .eq(WorkflowRunPauseEntity::getRunId, runId)
                .isNull(WorkflowRunPauseEntity::getResumedAt)
                .orderByDesc(WorkflowRunPauseEntity::getId));
        assertFalse(open.isEmpty(), "expected an open pause for run " + runId);
        return open.get(0);
    }

    private WorkflowGraph singleNodeGraph(String agentName) {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"%s","mode":{"type":"agent"},"agentName":"%s"}],
                 "edges":[]}
                """.formatted(agentName, agentName));
    }

    private WorkflowGraph twoNodeGraph() {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"builder","mode":{"type":"agent"},"agentName":"builder"},
                  {"name":"shipper","mode":{"type":"agent"},"agentName":"shipper"}],
                 "edges":[{"from":"builder","to":"shipper","kind":"success"}]}
                """);
    }

    private WorkflowGraph rejectGraph() {
        return parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"prep","mode":{"type":"agent"},"agentName":"prep"},
                  {"name":"builder","mode":{"type":"agent"},"agentName":"builder"},
                  {"name":"shipper","mode":{"type":"agent"},"agentName":"shipper","maxReworks":1,
                    "rejectTo":"prep","reworkPolicy":"targeted_fix"}],
                 "edges":[{"from":"prep","to":"builder","kind":"success"},
                          {"from":"builder","to":"shipper","kind":"success"}]}
                """);
    }

    private void agent(String name, long workspaceId) {
        AgentEntity agent = new AgentEntity();
        agent.setName(name);
        agent.setAgentType("react");
        agent.setWorkspaceId(workspaceId);
        agent.setEnabled(true);
        agents.insert(agent);
    }

    private void manualGate(String agentName, long workspaceId, String onFailure) {
        long agentId = agents.selectList(new LambdaQueryWrapper<AgentEntity>()
                        .eq(AgentEntity::getName, agentName)
                        .eq(AgentEntity::getWorkspaceId, workspaceId))
                .stream().findFirst().map(AgentEntity::getId).orElseThrow();
        gateService.create(agentId, workspaceId, new AgentQualityGateService.GateDefinition(
                agentName + "-gate", "manual", "after_execution", onFailure, "run", null, 60, true, 0));
    }

    @TestConfiguration
    static class PermissiveAclConfig {
        @Bean
        @Primary
        WorkflowAclPort permissiveAclPort() {
            return new WorkflowAclPort() {
                @Override public boolean agentExists(long ws, String n) { return true; }
                @Override public boolean agentIdExists(long ws, long id) { return true; }
                @Override public boolean channelAllowed(long ws, String n) { return true; }
                @Override public boolean employeeInWorkspace(long ws, String e) { return true; }
            };
        }
    }
}
