package com.aiworker.workflow.compiler;

import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class WorkflowDagValidator {
    private static final Pattern SUDO = Pattern.compile("(?i)\\bsudo\\b");
    private static final Pattern FAILURE_VARIABLE = Pattern.compile("\\b(failure|failed|error)\\b");

    public List<CompileError> validate(WorkflowGraph graph) {
        if (graph == null) return List.of();
        List<CompileError> errors = new ArrayList<>();
        if (!"2.0".equals(graph.schemaVersion())) return errors;
        if (graph.edges().stream().noneMatch(e -> e.kind() == EdgeKind.SUCCESS || e.kind() == EdgeKind.CONDITIONAL)) {
            errors.add(new CompileError("dag.no_edges", "edges", "v2 workflow requires at least one success or conditional edge"));
        }

        Map<String, Integer> indexes = new HashMap<>();
        for (int i = 0; i < graph.steps().size(); i++) {
            String name = graph.steps().get(i).name();
            if (name == null || name.isBlank()) continue;
            if (indexes.putIfAbsent(name, i) != null) {
                errors.add(CompileError.stepField(i, "name", "dag.duplicate_node", "duplicate node '" + name + "'"));
            }
        }

        Set<WorkflowEdge> seenEdges = new HashSet<>();
        Set<String> failureSources = new HashSet<>();
        Set<String> conditionalSources = new HashSet<>();
        List<List<Integer>> adjacency = new ArrayList<>();
        for (int i = 0; i < graph.steps().size(); i++) adjacency.add(new ArrayList<>());
        for (int i = 0; i < graph.edges().size(); i++) {
            WorkflowEdge edge = graph.edges().get(i);
            Integer from = indexes.get(edge.from());
            Integer to = indexes.get(edge.to());
            if (from == null || to == null) {
                errors.add(new CompileError("dag.edge_unknown_node", "edges[" + i + "]",
                        "edge references unknown node '" + (from == null ? edge.from() : edge.to()) + "'"));
                continue;
            }
            if (!seenEdges.add(edge)) {
                errors.add(new CompileError("dag.duplicate_edge", "edges[" + i + "]",
                        "duplicate edge from '" + edge.from() + "' to '" + edge.to() + "'"));
            }
            if (edge.kind() == EdgeKind.FAILURE) failureSources.add(edge.from());
            if (edge.kind() == EdgeKind.CONDITIONAL) {
                conditionalSources.add(edge.from());
                if (edge.expression() != null && FAILURE_VARIABLE.matcher(edge.expression()).find()) {
                    errors.add(new CompileError("dag.conditional_failure_variable", "edges[" + i + "].expression",
                            "conditional edges cannot reference failure-only variables"));
                }
            }
            adjacency.get(from).add(to);
        }
        for (String source : failureSources) {
            if (conditionalSources.contains(source)) {
                errors.add(new CompileError("dag.failure_conditional_overlap", "edges",
                        "node '" + source + "' cannot have both failure and conditional outgoing edges"));
            }
        }

        detectCycle(graph, adjacency, errors);
        for (int i = 0; i < graph.steps().size(); i++) {
            WorkflowStep step = graph.steps().get(i);
            validateNode(i, step, indexes, adjacency, errors);
        }
        return errors;
    }

    private void detectCycle(WorkflowGraph graph, List<List<Integer>> adjacency, List<CompileError> errors) {
        int[] color = new int[graph.steps().size()];
        List<Integer> stack = new ArrayList<>();
        for (int i = 0; i < color.length; i++) {
            if (color[i] == 0 && visitCycle(i, adjacency, color, stack, graph, errors)) break;
        }
    }

    private boolean visitCycle(int node, List<List<Integer>> adjacency, int[] color,
                               List<Integer> stack, WorkflowGraph graph, List<CompileError> errors) {
        color[node] = 1;
        stack.add(node);
        for (int next : adjacency.get(node)) {
            if (color[next] == 1) {
                int start = stack.indexOf(next);
                List<String> cycle = new ArrayList<>();
                for (int i = start; i < stack.size(); i++) cycle.add(graph.steps().get(stack.get(i)).name());
                cycle.add(graph.steps().get(next).name());
                errors.add(new CompileError("dag.cycle", "edges", "workflow contains a cycle: " + String.join(" -> ", cycle)));
                return true;
            }
            if (color[next] == 0 && visitCycle(next, adjacency, color, stack, graph, errors)) return true;
        }
        stack.remove(stack.size() - 1);
        color[node] = 2;
        return false;
    }

    private void validateNode(int index, WorkflowStep step, Map<String, Integer> indexes,
                              List<List<Integer>> adjacency, List<CompileError> errors) {
        StepMode mode = step.mode();
        if (mode instanceof StepMode.FanOut || mode instanceof StepMode.Collect) {
            errors.add(CompileError.step(index, "dag.legacy_fan_out_forbidden",
                    "v2 workflows express parallel branches with explicit edges, not fan_out/collect"));
        }
        NodeKind expected = expectedKind(mode);
        if (step.nodeKind() != expected) {
            errors.add(CompileError.stepField(index, "nodeKind", "dag.node_kind_mismatch",
                    "nodeKind " + step.nodeKind() + " does not match mode '" + mode.typeName() + "'"));
        }
        if (mode instanceof StepMode.Team team && (team.teamId() == null || team.teamId() <= 0)) {
            errors.add(CompileError.stepField(index, "mode.teamId", "dag.team_id_invalid", "teamId must be positive"));
        }
        if (mode instanceof StepMode.Script script) {
            if (script.command() == null || script.command().isBlank()) {
                errors.add(CompileError.stepField(index, "mode.command", "dag.script_command_required", "script command is required"));
            } else if (SUDO.matcher(script.command()).find()) {
                errors.add(CompileError.stepField(index, "mode.command", "dag.script_command_forbidden", "script command must not contain sudo"));
            }
        }
        if (mode instanceof StepMode.Approval approval) {
            if (approval.approverChannels() == null || approval.approverChannels().isEmpty()) {
                errors.add(CompileError.stepField(index, "mode.approverChannels", "dag.approval_channels_required",
                        "approval requires at least one approver channel"));
            }
            if (approval.approvalKind() == null || approval.approvalKind().isBlank()) {
                errors.add(CompileError.stepField(index, "mode.approvalKind", "dag.approval_kind_required", "approvalKind is required"));
            }
        }
        if (mode instanceof StepMode.Sop sop && (sop.sopCode() == null || sop.sopCode().isBlank())) {
            errors.add(CompileError.stepField(index, "mode.sopCode", "dag.sop_code_required", "sopCode is required"));
        }
        if (mode instanceof StepMode.Remote remote && (remote.command() == null || remote.command().isBlank())) {
            errors.add(CompileError.stepField(index, "mode.command", "dag.remote_command_required",
                    "remote command is required"));
        }
        if (step.reworkPolicy() != null && (step.rejectTo() == null || step.rejectTo().isBlank() || step.maxReworks() == null)) {
            errors.add(CompileError.stepField(index, "reworkPolicy", "dag.rework_policy_incomplete",
                    "reworkPolicy requires rejectTo and maxReworks"));
        }
        if (step.rejectTo() != null && !step.rejectTo().isBlank()) {
            Integer target = indexes.get(step.rejectTo());
            if (target == null || target == index) {
                errors.add(CompileError.stepField(index, "rejectTo", "dag.reject_to_invalid",
                        "rejectTo must reference another existing node"));
            } else if (!reachable(target, index, adjacency)) {
                errors.add(CompileError.stepField(index, "rejectTo", "dag.reject_to_unreachable",
                        "rejectTo '" + step.rejectTo() + "' cannot reach node '" + step.name() + "'"));
            }
        }
    }

    private static NodeKind expectedKind(StepMode mode) {
        if (mode instanceof StepMode.Agent) return NodeKind.AGENT;
        if (mode instanceof StepMode.Team) return NodeKind.TEAM;
        if (mode instanceof StepMode.Script) return NodeKind.SCRIPT;
        if (mode instanceof StepMode.Approval) return NodeKind.APPROVAL;
        if (mode instanceof StepMode.Sop) return NodeKind.SOP;
        if (mode instanceof StepMode.Remote) return NodeKind.REMOTE;
        return null;
    }

    private static boolean reachable(int from, int target, List<List<Integer>> adjacency) {
        Set<Integer> seen = new HashSet<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        queue.add(from);
        while (!queue.isEmpty()) {
            int current = queue.removeFirst();
            if (current == target) return true;
            if (seen.add(current)) queue.addAll(adjacency.get(current));
        }
        return false;
    }
}
