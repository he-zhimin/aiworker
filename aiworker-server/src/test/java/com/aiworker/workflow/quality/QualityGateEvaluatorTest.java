package com.aiworker.workflow.quality;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.hook.event.WorkflowGateEvent;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workflow.runtime.WorkflowEventService;
import com.aiworker.workflow.runtime.WorkflowLease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QualityGateEvaluatorTest {

    private static final WorkflowLease LEASE =
            new WorkflowLease(42L, 9L, "owner", 3L, Instant.now().plusSeconds(60));
    private static final String STAGE = "after_execution";

    @TempDir Path runDir;

    private AgentQualityGateService gates;
    private RunWorkspaceService runWorkspace;
    private WorkflowEventService events;
    private ApplicationEventPublisher publisher;
    private GateCommandExecutor executor;

    @BeforeEach
    void setUp() {
        gates = mock(AgentQualityGateService.class);
        runWorkspace = mock(RunWorkspaceService.class);
        events = mock(WorkflowEventService.class);
        publisher = mock(ApplicationEventPublisher.class);
        executor = mock(GateCommandExecutor.class);
        when(runWorkspace.ensure(9L, 42L)).thenReturn(runDir);
    }

    @Test
    void passesWhenAgentHasNoGates() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of());
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertFalse(decision.blocked());
        assertFalse(decision.requiresHuman());
        verifyNoInteractions(executor);
        verify(events, never()).append(any(WorkflowLease.class), anyString(), anyString(), anyMap());
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void commandGateFailsOnNonZeroExit() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(commandGate()));
        when(executor.run(runDir, "npm test", 60))
                .thenReturn(new GateCommandResult(2, false, "", "boom: assertion failed"));
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertEquals("fail", decision.onFailure());
        assertEquals("lint", decision.gateName());
        assertTrue(decision.message().contains("exitCode=2"));
        assertTrue(decision.message().contains("lint"));
        assertTrue(decision.message().contains("boom"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(events).append(eq(LEASE), eq("gate_failed"), eq("step1"), payload.capture());
        assertEquals(2, payload.getValue().get("exitCode"));
        verify(publisher).publishEvent(any(WorkflowGateEvent.class));
    }

    @Test
    void commandGateFailsOnTimeout() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(commandGate()));
        when(executor.run(runDir, "npm test", 60))
                .thenReturn(new GateCommandResult(-1, true, "", ""));
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.message().contains("timedOut=true"));
        verify(events).append(eq(LEASE), eq("gate_failed"), eq("step1"), anyMap());
    }

    @Test
    void manualGateRequiresHuman() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(manualGate()));
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.requiresHuman());
        assertEquals("human", decision.onFailure());
        assertTrue(decision.message().contains("manual gate awaiting approval: review"));
        verifyNoInteractions(executor);
        verify(events).append(eq(LEASE), eq("gate_paused"), eq("step1"), anyMap());
    }

    @Test
    void commandGateFailsClosedWithoutSandbox() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(commandGate()));
        QualityGateEvaluator evaluator = new QualityGateEvaluator(
                gates, runWorkspace, events, publisher, () -> null);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.message().contains("sandbox disabled; cannot run command gate lint"));
        verifyNoInteractions(executor);
    }

    @Test
    void repositoriesScopeRunsInsideReposDir() {
        AgentQualityGateEntity gate = commandGate();
        gate.setExecutionScope("repositories");
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(gate));
        when(executor.run(runDir.resolve("repos"), "npm test", 60))
                .thenReturn(new GateCommandResult(0, false, "ok", ""));
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertFalse(decision.blocked());
        verify(executor).run(runDir.resolve("repos"), "npm test", 60);
    }

    @Test
    void emitsGateEventAndHook() {
        when(gates.activeFor(12L, 9L, STAGE)).thenReturn(List.of(commandGate()));
        when(executor.run(runDir, "npm test", 60))
                .thenReturn(new GateCommandResult(0, false, "ok", ""));
        QualityGateEvaluator evaluator = evaluator(executor);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertFalse(decision.blocked());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(events).append(eq(LEASE), eq("gate_passed"), eq("step1"), payload.capture());
        assertEquals("lint", payload.getValue().get("gateName"));
        assertEquals(0, payload.getValue().get("exitCode"));

        ArgumentCaptor<Object> hook = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(hook.capture());
        assertTrue(hook.getValue() instanceof WorkflowGateEvent);
        WorkflowGateEvent gateEvent = (WorkflowGateEvent) hook.getValue();
        assertEquals("workflow:gate_passed", gateEvent.type());
        assertEquals(9L, gateEvent.workspaceId());
        assertEquals(42L, gateEvent.runId());
        assertEquals("lint", gateEvent.gateName());
    }

    private QualityGateEvaluator evaluator(GateCommandExecutor commandExecutor) {
        return new QualityGateEvaluator(gates, runWorkspace, events, publisher, () -> commandExecutor);
    }

    private static WorkflowStep step() {
        return new WorkflowStep("step1", "builder", 12L, "prompt",
                new StepMode.Agent(), 60, null, "out", "text");
    }

    private static AgentQualityGateEntity commandGate() {
        return gate(7L, "lint", "command", "fail", "run", "npm test", 60);
    }

    private static AgentQualityGateEntity manualGate() {
        return gate(8L, "review", "manual", "human", "run", null, 60);
    }

    private static AgentQualityGateEntity gate(long id, String name, String mode, String onFailure,
                                               String scope, String command, int timeoutSecs) {
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(id);
        gate.setAgentId(12L);
        gate.setWorkspaceId(9L);
        gate.setName(name);
        gate.setMode(mode);
        gate.setStage(STAGE);
        gate.setOnFailure(onFailure);
        gate.setExecutionScope(scope);
        gate.setCommandText(command);
        gate.setTimeoutSecs(timeoutSecs);
        gate.setEnabled(true);
        gate.setSortOrder(0);
        return gate;
    }
}
