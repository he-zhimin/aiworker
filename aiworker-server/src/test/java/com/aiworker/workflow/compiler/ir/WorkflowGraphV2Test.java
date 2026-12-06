package com.aiworker.workflow.compiler.ir;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowGraphV2Test {
    @Test
    void v2EdgesAreImmutableAndLegacyConstructorsStillWork() {
        var edge = new WorkflowEdge("a", "b", EdgeKind.SUCCESS, null);
        var graph = new WorkflowGraph("2.0", List.of(), List.of(), List.of(edge));
        assertEquals("a", graph.edges().get(0).from());
        assertThrows(UnsupportedOperationException.class, () -> graph.edges().clear());

        var legacyGraph = new WorkflowGraph("1.0", List.of(), List.of());
        assertTrue(legacyGraph.edges().isEmpty());

        var sequential = new WorkflowStep("a", "agent-a", null, "p",
                new StepMode.Sequential(), 30, new ErrorMode.Fail(), "out", "text");
        assertNull(sequential.nodeKind());
        assertNull(sequential.reworkPolicy());

        var agent = new WorkflowStep("a", null, null, null, new StepMode.Agent(),
                30, new ErrorMode.Fail(), "out", "text", null, 1, 1, null,
                NodeKind.AGENT, ReworkPolicy.TARGETED_FIX);
        assertEquals(NodeKind.AGENT, agent.nodeKind());
    }

    @Test
    void newNodeModesExposeStableTypeNames() {
        assertEquals("agent", new StepMode.Agent().typeName());
        assertEquals("team", new StepMode.Team(1L).typeName());
        assertEquals("script", new StepMode.Script("echo ok").typeName());
        assertEquals("approval", new StepMode.Approval("release", List.of("feishu"), "approve", 30).typeName());
        assertEquals("sop", new StepMode.Sop("release").typeName());
    }
}
