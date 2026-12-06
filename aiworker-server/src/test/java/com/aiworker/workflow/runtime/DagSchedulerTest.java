package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.WorkflowParser;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DagSchedulerTest {

    private final WorkflowParser parser = new WorkflowParser(new ObjectMapper());
    private final DagScheduler scheduler = new DagScheduler();

    @Test
    void diamondWaitsForBothBranchesAndJoinUsesOriginalStepOrder() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"join","mode":{"type":"agent"}},
                  {"name":"root","mode":{"type":"agent"}},
                  {"name":"right","mode":{"type":"agent"}},
                  {"name":"left","mode":{"type":"agent"}}],
                 "edges":[{"from":"root","to":"right","kind":"success"},
                          {"from":"root","to":"left","kind":"success"},
                          {"from":"left","to":"join","kind":"success"},
                          {"from":"right","to":"join","kind":"success"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        assertEquals(List.of("root"), scheduler.decide(graph, states).ready());
        states.put("root", DagNodeStatus.SUCCEEDED);
        assertEquals(List.of("right", "left"), scheduler.decide(graph, states).ready());
        states.put("left", DagNodeStatus.SUCCEEDED);
        states.put("right", DagNodeStatus.RUNNING);
        assertTrue(scheduler.decide(graph, states).ready().isEmpty());
        assertFalse(scheduler.decide(graph, states).runSucceeded());
        states.put("right", DagNodeStatus.SUCCEEDED);
        assertEquals(List.of("join"), scheduler.decide(graph, states).ready());
        states.put("join", DagNodeStatus.SUCCEEDED);
        DagDecision decision = scheduler.decide(graph, states);
        assertTrue(decision.ready().isEmpty());
        assertTrue(decision.runSucceeded());
    }

    @Test
    void readyOrderIsIndependentOfMapIterationAndCompletionOrder() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"third","mode":{"type":"agent"}},
                  {"name":"first","mode":{"type":"agent"}},
                  {"name":"second","mode":{"type":"agent"}},
                  {"name":"root","mode":{"type":"agent"}}],
                 "edges":[{"from":"root","to":"third","kind":"success"},
                          {"from":"root","to":"second","kind":"success"},
                          {"from":"root","to":"first","kind":"success"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        states.put("root", DagNodeStatus.SUCCEEDED);
        assertEquals(List.of("third", "first", "second"), scheduler.decide(graph, states).ready());
    }

    @Test
    void unrecoveredFailureSkipsDescendantsWithoutOverridingTerminalNodes() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"root","mode":{"type":"agent"}},
                  {"name":"bad","mode":{"type":"agent"}},
                  {"name":"join","mode":{"type":"agent"}},
                  {"name":"after","mode":{"type":"agent"}},
                  {"name":"other","mode":{"type":"agent"}}],
                 "edges":[{"from":"root","to":"bad","kind":"success"},
                          {"from":"root","to":"other","kind":"success"},
                          {"from":"bad","to":"join","kind":"success"},
                          {"from":"other","to":"join","kind":"success"},
                          {"from":"join","to":"after","kind":"success"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        states.put("root", DagNodeStatus.SUCCEEDED);
        states.put("bad", DagNodeStatus.FAILED);
        DagDecision decision = scheduler.decide(graph, states);
        assertEquals(List.of("other"), decision.ready());
        assertTrue(decision.skipped().isEmpty());
        assertFalse(decision.runSucceeded());

        states.put("other", DagNodeStatus.SUCCEEDED);
        decision = scheduler.decide(graph, states);
        assertEquals(Set.of("join", "after"), decision.skipped());
        assertTrue(decision.ready().isEmpty());

        states.put("join", DagNodeStatus.SUCCEEDED);
        decision = scheduler.decide(graph, states);
        assertTrue(decision.skipped().isEmpty());
        assertEquals(List.of("after"), decision.ready());
        assertFalse(decision.runSucceeded());

        states.put("join", DagNodeStatus.SKIPPED);
        decision = scheduler.decide(graph, states);
        assertEquals(Set.of("join", "after"), decision.skipped());
        assertTrue(decision.ready().isEmpty());
        assertFalse(decision.runSucceeded());
    }

    @Test
    void unfinishedRunsAreNotSuccessfulAndAllSkippedIsNotSuccessful() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"}},
                  {"name":"b","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"}]}
                """);
        Map<String, DagNodeStatus> states = new HashMap<>();
        states.put("a", DagNodeStatus.RUNNING);
        states.put("b", DagNodeStatus.PAUSED);
        assertFalse(scheduler.decide(graph, states).runSucceeded());
        states.put("a", DagNodeStatus.FAILED);
        states.put("b", DagNodeStatus.SKIPPED);
        assertFalse(scheduler.decide(graph, states).runSucceeded());
    }

    @Test
    void decisionsAreImmutableSnapshots() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"only","mode":{"type":"agent"}}]}
                """);
        DagDecision decision = scheduler.decide(graph, Map.of());
        assertEquals(List.of("only"), decision.ready());
        assertThrows(UnsupportedOperationException.class, () -> decision.ready().clear());
        assertThrows(UnsupportedOperationException.class, () -> decision.skipped().clear());
    }
}
