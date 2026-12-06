package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.ReworkPolicy;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ReworkPolicyEngineTest {

    private final WorkflowParser parser = new WorkflowParser(new ObjectMapper());
    private final ReworkPolicyEngine engine = new ReworkPolicyEngine();

    @Test
    void retriesAndReworksAreBoundedAndDefaultToOneExecution() {
        WorkflowStep defaults = step("a", null, null, null, null);
        assertFalse(engine.retry(defaults, 0));
        assertFalse(engine.retry(defaults, 1));
        assertFalse(engine.retry(defaults, -1));
        assertEquals(ReworkDecision.TARGETED_FIX, engine.rework(defaults, 0));
        assertEquals(ReworkDecision.NONE, engine.rework(defaults, 1));

        WorkflowStep bounded = step("a", null, 2, 1, ReworkPolicy.FULL_REDO);
        assertTrue(engine.retry(bounded, 0));
        assertFalse(engine.retry(bounded, 1));
        assertFalse(engine.retry(bounded, 2));
        assertEquals(ReworkDecision.FULL_REDO, engine.rework(bounded, 0));
        assertEquals(ReworkDecision.NONE, engine.rework(bounded, 1));

        WorkflowStep noRework = step("a", null, null, 0, null);
        assertEquals(ReworkDecision.NONE, engine.rework(noRework, 0));
    }

    @Test
    void fullRedoIncludesOnlyNodesOnPathsBackToRejectingNode() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"up","mode":{"type":"agent"}},
                  {"name":"fix","mode":{"type":"agent"}},
                  {"name":"left","mode":{"type":"agent"}},
                  {"name":"right","mode":{"type":"agent"}},
                  {"name":"review","mode":{"type":"approval"},"rejectTo":"fix"},
                  {"name":"publish","mode":{"type":"agent"}}],
                 "edges":[
                  {"from":"up","to":"fix","kind":"success"},
                  {"from":"fix","to":"left","kind":"success"},
                  {"from":"fix","to":"right","kind":"success"},
                  {"from":"left","to":"review","kind":"success"},
                  {"from":"right","to":"review","kind":"success"},
                  {"from":"review","to":"publish","kind":"success"}]}
                """);

        assertEquals(Set.of("fix", "left", "right", "review"),
                engine.affectedNodes(graph, "review", "fix", ReworkDecision.FULL_REDO));
        assertEquals(Set.of("fix"),
                engine.affectedNodes(graph, "review", "fix", ReworkDecision.TARGETED_FIX));
        assertEquals(Set.of(), engine.affectedNodes(graph, "review", "fix", ReworkDecision.NONE));
    }

    @Test
    void rejectsUnknownOrUnreachableRejectTargetsWithoutPartialResults() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"fix","mode":{"type":"agent"}},
                  {"name":"review","mode":{"type":"approval"},"rejectTo":"fix"},
                  {"name":"other","mode":{"type":"agent"}}],
                 "edges":[{"from":"review","to":"other","kind":"success"}]}
                """);

        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> engine.affectedNodes(graph, "review", "missing", ReworkDecision.FULL_REDO));
        assertTrue(unknown.getMessage().contains("missing"));

        IllegalArgumentException unreachable = assertThrows(IllegalArgumentException.class,
                () -> engine.affectedNodes(graph, "review", "fix", ReworkDecision.TARGETED_FIX));
        assertTrue(unreachable.getMessage().contains("fix"));
        assertTrue(unreachable.getMessage().contains("review"));

        IllegalArgumentException unknownRejector = assertThrows(IllegalArgumentException.class,
                () -> engine.affectedNodes(graph, "missing", "other", ReworkDecision.FULL_REDO));
        assertTrue(unknownRejector.getMessage().contains("missing"));
    }

    private static WorkflowStep step(String name, String rejectTo, Integer maxAttempts,
                                      Integer maxReworks, ReworkPolicy policy) {
        return new WorkflowStep(name, null, null, null, new StepMode.Agent(),
                null, null, null, null, rejectTo, maxAttempts, maxReworks, null,
                NodeKind.AGENT, policy);
    }
}
