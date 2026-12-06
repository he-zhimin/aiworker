package com.aiworker.workflow.quality;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.runtime.RunWorkspaceService;
import com.aiworker.workflow.runtime.WorkflowEventService;
import com.aiworker.workflow.runtime.WorkflowLease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QualityGateMrModeTest {

    private static final String STAGE = "before_publish";
    private static final long WORKSPACE_ID = 99L;
    private static final long RUN_ID = 1L;
    private static final WorkflowLease LEASE =
            new WorkflowLease(RUN_ID, WORKSPACE_ID, "owner", 3L, Instant.now().plusSeconds(3600));

    @TempDir Path runDir;

    @Mock AgentQualityGateService gates;
    @Mock RunWorkspaceService runWorkspace;
    @Mock WorkflowEventService events;
    @Mock ApplicationEventPublisher publisher;
    @Mock RunDeliveryPort deliveries;

    @BeforeEach
    void setUp() {
        when(runWorkspace.ensure(WORKSPACE_ID, RUN_ID)).thenReturn(runDir);
    }

    @Test
    void mrGatePassesWhenEveryRunDeliveryIsMerged() {
        when(gates.activeFor(12L, WORKSPACE_ID, STAGE)).thenReturn(List.of(mrGate()));
        when(deliveries.deliveriesForRun(WORKSPACE_ID, RUN_ID)).thenReturn(List.of(
                new RunDeliveryPort.DeliveryState(1L, "github", 10, "merged", true)));

        GateDecision decision = evaluator().evaluate(LEASE, step(), STAGE);

        assertFalse(decision.blocked());
        verify(events).append(eq(LEASE), eq("gate_passed"), eq("step1"), anyMap());
    }

    @Test
    void mrGateBlocksWithoutLinkedDeliveryAndNamesRun() {
        when(gates.activeFor(12L, WORKSPACE_ID, STAGE)).thenReturn(List.of(mrGate()));
        when(deliveries.deliveriesForRun(WORKSPACE_ID, RUN_ID)).thenReturn(List.of());

        GateDecision decision = evaluator().evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.message().contains("runId=" + RUN_ID), decision.message());
        assertTrue(decision.message().contains("gate=mr-gate"), decision.message());
        verify(events).append(eq(LEASE), eq("gate_failed"), eq("step1"), anyMap());
    }

    @Test
    void mrGateBlocksWhileAnyDeliveryIsOpen() {
        when(gates.activeFor(12L, WORKSPACE_ID, STAGE)).thenReturn(List.of(mrGate()));
        when(deliveries.deliveriesForRun(WORKSPACE_ID, RUN_ID)).thenReturn(List.of(
                new RunDeliveryPort.DeliveryState(1L, "github", 10, "merged", true),
                new RunDeliveryPort.DeliveryState(2L, "github", 11, "open", false)));

        GateDecision decision = evaluator().evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.message().contains("open=1"), decision.message());
        verify(events).append(eq(LEASE), eq("gate_failed"), eq("step1"), anyMap());
    }

    @Test
    void mrGateWithoutDeliveryPortFailsClosed() {
        when(gates.activeFor(12L, WORKSPACE_ID, STAGE)).thenReturn(List.of(mrGate()));
        QualityGateEvaluator evaluator = new QualityGateEvaluator(
                gates, runWorkspace, events, publisher, () -> null, () -> null);

        GateDecision decision = evaluator.evaluate(LEASE, step(), STAGE);

        assertTrue(decision.blocked());
        assertTrue(decision.message().contains("gate=mr-gate"), decision.message());
    }

    private QualityGateEvaluator evaluator() {
        return new QualityGateEvaluator(gates, runWorkspace, events, publisher, () -> null, () -> deliveries);
    }

    private static WorkflowStep step() {
        return new WorkflowStep("step1", "builder", 12L, "prompt",
                new StepMode.Agent(), 60, null, "out", "text");
    }

    private static AgentQualityGateEntity mrGate() {
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(9L);
        gate.setAgentId(12L);
        gate.setWorkspaceId(WORKSPACE_ID);
        gate.setName("mr-gate");
        gate.setMode("mr");
        gate.setStage(STAGE);
        gate.setOnFailure("reject");
        gate.setExecutionScope("run");
        gate.setEnabled(true);
        gate.setSortOrder(0);
        return gate;
    }
}
