package com.aiworker.sop.service;

import org.springframework.stereotype.Component;
import com.aiworker.sop.dto.SopCapabilityRefs;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.dto.SopValidationResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Structural validation for SOP graphs. Mirrors the invariants enforced by
 * the StaffDeck-style state machine: one entry, unique nodes, valid edges,
 * full reachability and guaranteed termination.
 */
@Component
public class SopGraphValidator {

    public SopValidationResult validate(SopGraph graph) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (graph == null) {
            return SopValidationResult.failed(List.of("SOP graph is null"), warnings);
        }
        List<SopNode> nodes = graph.getNodes() == null ? List.of() : graph.getNodes();
        List<SopEdge> edges = graph.getEdges() == null ? List.of() : graph.getEdges();
        if (nodes.isEmpty()) {
            errors.add("SOP 至少需要一个节点");
        }

        Set<String> nodeIds = new LinkedHashSet<>();
        for (SopNode node : nodes) {
            if (node == null || node.getNodeId() == null || node.getNodeId().isBlank()) {
                errors.add("存在 nodeId 为空的节点");
                continue;
            }
            if (!nodeIds.add(node.getNodeId())) {
                errors.add("nodeId 重复: " + node.getNodeId());
            }
            if (node.getName() == null || node.getName().isBlank()) {
                warnings.add("节点 " + node.getNodeId() + " 没有 name");
            }
            if ("subflow".equalsIgnoreCase(node.getType())
                    && (node.getSubSopId() == null || node.getSubSopId().isBlank())) {
                errors.add("subflow 节点必须配置 subSopId: " + node.getNodeId());
            }
            boolean orchestrationNode = "terminal".equalsIgnoreCase(node.getType())
                    || "subflow".equalsIgnoreCase(node.getType());
            if ((node.getInstruction() == null || node.getInstruction().isBlank())
                    && !orchestrationNode) {
                warnings.add("节点 " + node.getNodeId() + " 没有 instruction");
            }
            validateCapabilityRefs(node, errors);
        }

        String start = graph.getStartNodeId();
        if (start == null || start.isBlank()) {
            errors.add("缺少 startNodeId");
        } else if (!nodeIds.contains(start)) {
            errors.add("startNodeId 指向不存在的节点: " + start);
        }

        List<String> terminals = graph.getTerminalNodeIds() == null
                ? List.of() : graph.getTerminalNodeIds();
        if (terminals.isEmpty()) {
            errors.add("至少需要一个 terminalNodeIds");
        }
        for (String terminal : terminals) {
            if (!nodeIds.contains(terminal)) {
                errors.add("terminalNodeIds 指向不存在的节点: " + terminal);
            }
        }

        Map<String, List<String>> adjacency = new HashMap<>();
        Set<String> seenEdges = new HashSet<>();
        for (SopEdge edge : edges) {
            if (edge == null || edge.getFrom() == null || edge.getTo() == null) {
                errors.add("存在缺少 from/to 的边");
                continue;
            }
            if (!nodeIds.contains(edge.getFrom())) {
                errors.add("边 from 指向不存在的节点: " + edge.getFrom());
            }
            if (!nodeIds.contains(edge.getTo())) {
                errors.add("边 to 指向不存在的节点: " + edge.getTo());
            }
            if (!seenEdges.add(edge.getFrom() + "->" + edge.getTo())) {
                warnings.add("重复边: " + edge.getFrom() + " -> " + edge.getTo());
            }
            adjacency.computeIfAbsent(edge.getFrom(), key -> new ArrayList<>()).add(edge.getTo());
        }

        if (start != null && nodeIds.contains(start)) {
            Set<String> reachable = bfs(start, adjacency);
            for (String nodeId : nodeIds) {
                if (!reachable.contains(nodeId)) {
                    errors.add("节点从 startNodeId 不可达: " + nodeId);
                }
            }
            Map<String, List<String>> reverse = reverse(adjacency);
            Set<String> canTerminate = new HashSet<>();
            for (String terminal : terminals) {
                if (nodeIds.contains(terminal)) {
                    canTerminate.addAll(bfs(terminal, reverse));
                }
            }
            // StaffDeck treats a handoff node as an implicit terminal: the flow
            // ends in a human takeover, so it does not need an outgoing edge.
            for (SopNode node : nodes) {
                if (node != null && "handoff".equalsIgnoreCase(node.getType())) {
                    canTerminate.addAll(bfs(node.getNodeId(), reverse));
                }
            }
            for (String nodeId : nodeIds) {
                String type = nodeType(nodes, nodeId);
                if (!canTerminate.contains(nodeId)
                        && !"terminal".equalsIgnoreCase(type)
                        && !"handoff".equalsIgnoreCase(type)) {
                    errors.add("节点无法到达任何终止节点: " + nodeId);
                }
            }
        }

        return errors.isEmpty()
                ? SopValidationResult.ok(warnings)
                : SopValidationResult.failed(errors, warnings);
    }

    private void validateCapabilityRefs(SopNode node, List<String> errors) {
        SopCapabilityRefs refs = node.getCapabilityRefs();
        if (refs == null) {
            return;
        }
        if (refs.getRequiredToolIds() != null && refs.getToolIds() != null) {
            for (String required : refs.getRequiredToolIds()) {
                if (required != null && !refs.getToolIds().contains(required)) {
                    errors.add("节点 " + node.getNodeId() + " 的 required_tool_ids 不在 tool_ids 中: " + required);
                }
            }
        }
        if (refs.getRequiredKnowledgeBaseIds() != null && refs.getKnowledgeBaseIds() != null) {
            for (String required : refs.getRequiredKnowledgeBaseIds()) {
                if (required != null && !refs.getKnowledgeBaseIds().contains(required)) {
                    errors.add("节点 " + node.getNodeId()
                            + " 的 required_knowledge_base_ids 不在 knowledge_base_ids 中: " + required);
                }
            }
        }
        if (refs.getRequiredGeneralSkillIds() != null && refs.getGeneralSkillIds() != null) {
            for (String required : refs.getRequiredGeneralSkillIds()) {
                if (required != null && !refs.getGeneralSkillIds().contains(required)) {
                    errors.add("节点 " + node.getNodeId()
                            + " 的 required_general_skill_ids 不在 general_skill_ids 中: " + required);
                }
            }
        }
    }

    private Set<String> bfs(String start, Map<String, List<String>> adjacency) {
        Set<String> visited = new LinkedHashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            for (String next : adjacency.getOrDefault(current, List.of())) {
                if (!visited.contains(next)) {
                    queue.addLast(next);
                }
            }
        }
        return visited;
    }

    private Map<String, List<String>> reverse(Map<String, List<String>> adjacency) {
        Map<String, List<String>> reversed = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : adjacency.entrySet()) {
            for (String next : entry.getValue()) {
                reversed.computeIfAbsent(next, key -> new ArrayList<>()).add(entry.getKey());
            }
        }
        return reversed;
    }

    private String nodeType(List<SopNode> nodes, String nodeId) {
        for (SopNode node : nodes) {
            if (node != null && nodeId.equals(node.getNodeId())) {
                return node.getType();
            }
        }
        return null;
    }
}