package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DagEdgeRoutingTest {

    private final WorkflowParser parser = new WorkflowParser(new ObjectMapper());
    private final DagScheduler scheduler = new DagScheduler();

    @Test
    void falseConditionalSkipsBranchAndFailureUsesRecoveryNode() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"yes","mode":{"type":"agent"}},
                  {"name":"recover","mode":{"type":"agent"}},
                  {"name":"join","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"yes","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"recover","kind":"failure"},
                          {"from":"yes","to":"join","kind":"success"},
                          {"from":"recover","to":"join","kind":"success"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        states.put("a", DagNodeStatus.SUCCEEDED);
        DagDecision decision = scheduler.decide(graph, states, Map.of("ok", false));
        assertEquals(Set.of("yes", "recover", "join"), decision.skipped());
        assertTrue(decision.ready().isEmpty());

        states.clear();
        states.put("a", DagNodeStatus.FAILED);
        decision = scheduler.decide(graph, states, Map.of());
        assertEquals(Set.of("recover"), scheduler.selectedSuccessors(graph, "a", DagNodeStatus.FAILED, Map.of()));
        assertEquals(Set.of("yes"), decision.skipped());
        assertEquals(List.of("recover"), decision.ready());

        states.put("recover", DagNodeStatus.RUNNING);
        decision = scheduler.decide(graph, states, Map.of());
        assertEquals(Set.of("yes"), decision.skipped());
        assertTrue(decision.ready().isEmpty());
        states.put("recover", DagNodeStatus.SUCCEEDED);
        decision = scheduler.decide(graph, states, Map.of());
        assertEquals(List.of("join"), decision.ready());
        assertFalse(decision.runSucceeded());
    }

    @Test
    void conditionalExpressionFailureIsNotSilentlyFalse() {
        WorkflowEdge missing = new WorkflowEdge("a", "b", EdgeKind.CONDITIONAL, "{{ outputs.missing.value }}");
        assertThrows(IllegalStateException.class, () -> new DagEdgeEvaluator().matches(missing, Map.of()));
        WorkflowEdge invalid = new WorkflowEdge("a", "b", EdgeKind.CONDITIONAL, "{{ outputs.ok }}");
        assertThrows(IllegalStateException.class,
                () -> new DagEdgeEvaluator().matches(invalid, Map.of("ok", "yes")));
    }

    @Test
    void conditionalRequiresStrictBooleanAndTwoArgumentDecideRejectsIt() {
        DagEdgeEvaluator evaluator = new DagEdgeEvaluator();
        WorkflowEdge edge = new WorkflowEdge("a", "b", EdgeKind.CONDITIONAL, "{{ outputs.ok }}");
        assertTrue(evaluator.matches(edge, Map.of("ok", true)));
        assertTrue(evaluator.matches(edge, Map.of("ok", " TRUE ")));
        assertFalse(evaluator.matches(edge, Map.of("ok", false)));
        assertTrue(evaluator.matches(new WorkflowEdge("a", "b", EdgeKind.SUCCESS, null), Map.of()));
        assertFalse(evaluator.matches(new WorkflowEdge("a", "b", EdgeKind.FAILURE, null), Map.of()));

        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"}]}
                """);
        assertThrows(IllegalArgumentException.class, () -> scheduler.decide(graph, Map.of()));
    }

    @Test
    void persistedRouteDoesNotFlipWhenLaterOutputsOverwriteSameVariable() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"b","mode":{"type":"agent"},"outputVar":"ok"},
                  {"name":"c","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ not outputs.ok }}"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        states.put("a", DagNodeStatus.SUCCEEDED);
        Map<String, Set<String>> routes = new HashMap<>();
        routes.put("a", scheduler.selectedSuccessors(graph, "a", DagNodeStatus.SUCCEEDED, Map.of("ok", true)));

        DagDecision decision = scheduler.decide(graph, states, Map.of("ok", false), routes);
        assertEquals(List.of("b"), decision.ready());
        assertEquals(Set.of("c"), decision.skipped());
        assertEquals(routes, decision.selectedSuccessors());
    }

    @Test
    void successAndConditionalSuccessorsAreSelectedOnlyOnSuccess() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}},
                  {"name":"c","mode":{"type":"agent"}},
                  {"name":"d","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"c","kind":"conditional","expression":"{{ outputs.ok }}"},
                          {"from":"a","to":"d","kind":"failure"}]}
                """);
        assertEquals(Set.of("b", "c"), scheduler.selectedSuccessors(
                graph, "a", DagNodeStatus.SUCCEEDED, Map.of("ok", true)));
        assertEquals(Set.of("b"), scheduler.selectedSuccessors(
                graph, "a", DagNodeStatus.SUCCEEDED, Map.of("ok", false)));
        assertEquals(Set.of("d"), scheduler.selectedSuccessors(
                graph, "a", DagNodeStatus.FAILED, Map.of("ok", true)));
        assertTrue(scheduler.selectedSuccessors(graph, "a", DagNodeStatus.RUNNING, Map.of()).isEmpty());
    }
}
