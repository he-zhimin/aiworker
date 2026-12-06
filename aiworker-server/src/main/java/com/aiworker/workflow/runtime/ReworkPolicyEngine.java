package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.ReworkPolicy;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public class ReworkPolicyEngine {

    public boolean retry(WorkflowStep step, int completedAttempts) {
        int max = step.maxAttempts() == null ? 1 : step.maxAttempts();
        return completedAttempts >= 0 && completedAttempts < max - 1;
    }

    public ReworkDecision rework(WorkflowStep approvalStep, int completedReworks) {
        int max = approvalStep.maxReworks() == null ? 1 : approvalStep.maxReworks();
        if (completedReworks >= max) {
            return ReworkDecision.NONE;
        }
        return approvalStep.reworkPolicy() == ReworkPolicy.FULL_REDO
                ? ReworkDecision.FULL_REDO : ReworkDecision.TARGETED_FIX;
    }

    public Set<String> affectedNodes(WorkflowGraph graph, String rejectedBy, String rejectTo,
                                     ReworkDecision decision) {
        Set<String> names = new HashSet<>();
        graph.steps().forEach(step -> names.add(step.name()));
        requireNode(names, rejectedBy, "rejectedBy");
        requireNode(names, rejectTo, "rejectTo");

        Map<String, Set<String>> forward = new HashMap<>();
        Map<String, Set<String>> reverse = new HashMap<>();
        for (WorkflowEdge edge : graph.edges()) {
            forward.computeIfAbsent(edge.from(), ignored -> new LinkedHashSet<>()).add(edge.to());
            reverse.computeIfAbsent(edge.to(), ignored -> new LinkedHashSet<>()).add(edge.from());
        }
        if (!reachable(forward, rejectTo).contains(rejectedBy)) {
            throw new IllegalArgumentException("rejectTo '" + rejectTo
                    + "' cannot reach rejectedBy '" + rejectedBy + "'");
        }
        if (decision == ReworkDecision.NONE) {
            return Set.of();
        }
        if (decision == ReworkDecision.TARGETED_FIX) {
            return Set.of(rejectTo);
        }
        Set<String> affected = reachable(forward, rejectTo);
        affected.retainAll(reachable(reverse, rejectedBy));
        return Set.copyOf(affected);
    }

    private static void requireNode(Set<String> names, String name, String field) {
        if (!names.contains(name)) {
            throw new IllegalArgumentException(field + " '" + name + "' does not exist in workflow graph");
        }
    }

    private static Set<String> reachable(Map<String, Set<String>> edges, String start) {
        Set<String> visited = new LinkedHashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        visited.add(start);
        pending.add(start);
        while (!pending.isEmpty()) {
            for (String next : edges.getOrDefault(pending.removeFirst(), Set.of())) {
                if (visited.add(next)) {
                    pending.addLast(next);
                }
            }
        }
        return visited;
    }
}
