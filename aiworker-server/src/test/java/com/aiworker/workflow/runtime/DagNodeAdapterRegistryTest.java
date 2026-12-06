package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DagNodeAdapterRegistryTest {

    private final PayloadStore payloads = mock(PayloadStore.class);

    @Test
    void agentAndTeamUseSeparateAdaptersWithoutMutatingContext() {
        StepResult agentResult = StepResult.succeeded("mwf://99/a", "text", "agent-ok", "ok");
        AtomicReference<WorkflowStep> invoked = new AtomicReference<>();
        DagNodeAdapterRegistry registry = new DagNodeAdapterRegistry(List.of(
                new AgentWorkflowAdapter((step, ctx) -> {
                    invoked.set(step);
                    return agentResult;
                }),
                new TeamWorkflowAdapter((teamId, ws, prompt, parent, timeout, execution) ->
                        new TeamNodeResult("team-ok", Map.of()), payloads)
        ));
        WorkflowRunContext context = new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of());
        WorkflowStep agent = step("a", new StepMode.Agent(), NodeKind.AGENT);
        WorkflowStep team = step("t", new StepMode.Team(7L), NodeKind.TEAM);
        DagExecution execution = new DagExecution(new WorkflowLease(1L, 99L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "key");
        assertSame(agentResult, registry.adapter(NodeKind.AGENT).execute(agent, context, execution));
        assertSame(agent, invoked.get());
        assertEquals(agent.agentId(), invoked.get().agentId());
        assertEquals(agent.promptTemplate(), invoked.get().promptTemplate());
        assertEquals(agent.outputVar(), invoked.get().outputVar());
        assertEquals("team-ok", registry.adapter(NodeKind.TEAM).execute(team, context, execution).outputValue());
        assertTrue(context.outputs().isEmpty());
    }

    @Test
    void teamRendersPromptAndPassesExecutionBoundary() {
        AtomicReference<List<Object>> call = new AtomicReference<>();
        TeamWorkflowAdapter adapter = new TeamWorkflowAdapter((teamId, ws, prompt, parent, timeout, execution) -> {
            call.set(List.of(teamId, ws, prompt, parent, timeout, execution.dispatchKey()));
            return new TeamNodeResult("ok", Map.of());
        }, payloads);
        WorkflowRunContext context = new WorkflowRunContext(11L, 99L, 2L, 3L, Map.of("topic", "DAG"));
        WorkflowStep team = new WorkflowStep("team-node", null, null, "Build {{ inputs.topic }}",
                new StepMode.Team(7L), 45, null, "result", "text", null, 1, 0, null, NodeKind.TEAM, null);
        DagExecution execution = new DagExecution(new WorkflowLease(11L, 99L, "owner", 2,
                Instant.parse("2026-12-02T00:00:30Z")), 2, 1, "dispatch");
        StepResult result = adapter.execute(team, context, execution);
        assertEquals(List.of(7L, 99L, "Build DAG", "11", 45, "dispatch"), call.get());
        assertEquals("ok", result.outputValue());
        assertTrue(context.outputs().isEmpty());
    }

    @Test
    void productionAgentAdapterReusesSequentialModeAndPreservesStepFields() {
        StepAdapterRegistry stepAdapters = mock(StepAdapterRegistry.class);
        StepAdapter sequential = mock(StepAdapter.class);
        when(stepAdapters.get("sequential")).thenReturn(sequential);
        StepResult expected = StepResult.succeeded("uri", "text", "ok", "ok");
        when(sequential.execute(any(), any())).thenReturn(expected);
        AgentWorkflowAdapter adapter = new AgentWorkflowAdapter(stepAdapters);
        WorkflowStep agent = step("a", new StepMode.Agent(), NodeKind.AGENT);
        WorkflowRunContext context = new WorkflowRunContext(1L, 99L, 2L, 3L, Map.of());
        DagExecution execution = new DagExecution(new WorkflowLease(1L, 99L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "key");

        assertSame(expected, adapter.execute(agent, context, execution));
        org.mockito.ArgumentCaptor<WorkflowStep> captor = org.mockito.ArgumentCaptor.forClass(WorkflowStep.class);
        verify(sequential).execute(captor.capture(), eq(context));
        WorkflowStep converted = captor.getValue();
        assertEquals(new StepMode.Sequential(), converted.mode());
        assertEquals(agent.agentId(), converted.agentId());
        assertEquals(agent.promptTemplate(), converted.promptTemplate());
        assertEquals(agent.outputVar(), converted.outputVar());
        assertEquals(agent.timeoutSecs(), converted.timeoutSecs());
    }

    @Test
    void duplicateAndMissingAdaptersFailClosed() {
        DagNodeAdapter first = new AgentWorkflowAdapter((step, ctx) -> StepResult.failed("first"));
        DagNodeAdapter second = new AgentWorkflowAdapter((step, ctx) -> StepResult.failed("second"));
        assertThrows(IllegalStateException.class, () -> new DagNodeAdapterRegistry(List.of(first, second)));
        DagNodeAdapterRegistry registry = new DagNodeAdapterRegistry(List.of(first));
        assertThrows(IllegalArgumentException.class, () -> registry.adapter(NodeKind.TEAM));
    }

    private WorkflowStep step(String name, StepMode mode, NodeKind kind) {
        return new WorkflowStep(name, null, 4L, "hello", mode, 30, null, "out", "text",
                null, 1, 0, null, kind, null);
    }
}
