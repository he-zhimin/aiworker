package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class DagScheduler {

    private final DagEdgeEvaluator edgeEvaluator = new DagEdgeEvaluator();

    public DagDecision decide(WorkflowGraph graph, Map<String, DagNodeStatus> statuses) {
        if (graph.edges().stream().anyMatch(edge -> edge.kind() == EdgeKind.CONDITIONAL)) {
            throw new IllegalArgumentException("conditional edges require outputs");
        }
        return decide(graph, statuses, Map.of());
    }

    public DagDecision decide(WorkflowGraph graph, Map<String, DagNodeStatus> statuses,
                              Map<String, Object> outputs) {
        return decide(graph, statuses, outputs, Map.of());
    }

    public DagDecision decide(WorkflowGraph graph, Map<String, DagNodeStatus> statuses,
                              Map<String, Object> outputs, Map<String, Set<String>> persistedRoutes) {
        Map<String, DagNodeStatus> states = new HashMap<>(statuses);
        Map<String, Set<String>> selected = new HashMap<>();
        persistedRoutes.forEach((name, routes) -> selected.put(name, Set.copyOf(routes)));
        for (WorkflowStep step : graph.steps()) {
            DagNodeStatus state = status(step.name(), states);
            if ((state == DagNodeStatus.SUCCEEDED || state == DagNodeStatus.FAILED)
                    && !selected.containsKey(step.name())) {
                selected.put(step.name(), selectedSuccessors(graph, step.name(), state, outputs));
            }
        }

        boolean changed;
        do {
            changed = false;
            for (WorkflowStep step : graph.steps()) {
                if (status(step.name(), states) != DagNodeStatus.PENDING) {
                    continue;
                }
                List<WorkflowEdge> incoming = incoming(graph, step.name());
                boolean unrecoveredFailure = incoming.stream().anyMatch(edge ->
                        status(edge.from(), states) == DagNodeStatus.FAILED
                                && !selected.getOrDefault(edge.from(), Set.of()).contains(step.name()));
                if (!incoming.isEmpty()
                        && incoming.stream().allMatch(edge -> isTerminal(status(edge.from(), states)))
                        && (unrecoveredFailure || incoming.stream()
                                .noneMatch(edge -> selected.getOrDefault(edge.from(), Set.of()).contains(step.name())))) {
                    states.put(step.name(), DagNodeStatus.SKIPPED);
                    changed = true;
                }
            }
        } while (changed);

        List<String> ready = new ArrayList<>();
        for (WorkflowStep step : graph.steps()) {
            if (status(step.name(), states) != DagNodeStatus.PENDING) {
                continue;
            }
            List<WorkflowEdge> incoming = incoming(graph, step.name());
            boolean selectedIncoming = incoming.stream()
                    .anyMatch(edge -> selected.getOrDefault(edge.from(), Set.of()).contains(step.name()));
            boolean dependenciesTerminal = incoming.stream()
                    .filter(edge -> edge.kind() != EdgeKind.FAILURE)
                    .allMatch(edge -> isTerminal(status(edge.from(), states)));
            if (incoming.isEmpty() || selectedIncoming && dependenciesTerminal) {
                ready.add(step.name());
            }
        }

        boolean allTerminal = graph.steps().stream()
                .allMatch(step -> isTerminal(status(step.name(), states)));
        boolean hasFailure = graph.steps().stream()
                .anyMatch(step -> status(step.name(), states) == DagNodeStatus.FAILED);
        boolean hasSuccess = graph.steps().stream()
                .anyMatch(step -> status(step.name(), states) == DagNodeStatus.SUCCEEDED);
        return new DagDecision(ready, skippedNames(graph, states),
                allTerminal && !hasFailure && hasSuccess, selected);
    }

    public Set<String> selectedSuccessors(WorkflowGraph graph, String from, DagNodeStatus status,
                                          Map<String, Object> outputs) {
        if (status != DagNodeStatus.SUCCEEDED && status != DagNodeStatus.FAILED) {
            return Set.of();
        }
        Set<String> successors = new LinkedHashSet<>();
        for (WorkflowEdge edge : graph.edges()) {
            if (!edge.from().equals(from)) {
                continue;
            }
            boolean matches = status == DagNodeStatus.SUCCEEDED
                    ? edge.kind() == EdgeKind.SUCCESS
                    || edge.kind() == EdgeKind.CONDITIONAL && edgeEvaluator.matches(edge, outputs)
                    : edge.kind() == EdgeKind.FAILURE;
            if (matches) {
                successors.add(edge.to());
            }
        }
        return successors;
    }

    private List<WorkflowEdge> incoming(WorkflowGraph graph, String name) {
        return graph.edges().stream().filter(edge -> edge.to().equals(name)).toList();
    }

    private Set<String> skippedNames(WorkflowGraph graph, Map<String, DagNodeStatus> states) {
        Set<String> skipped = new LinkedHashSet<>();
        for (WorkflowStep step : graph.steps()) {
            if (status(step.name(), states) == DagNodeStatus.SKIPPED) {
                skipped.add(step.name());
            }
        }
        return skipped;
    }

    private boolean isTerminal(DagNodeStatus status) {
        return status == DagNodeStatus.SUCCEEDED
                || status == DagNodeStatus.SKIPPED || status == DagNodeStatus.FAILED;
    }

    private DagNodeStatus status(String name, Map<String, DagNodeStatus> states) {
        return states.getOrDefault(name, DagNodeStatus.PENDING);
    }
}
