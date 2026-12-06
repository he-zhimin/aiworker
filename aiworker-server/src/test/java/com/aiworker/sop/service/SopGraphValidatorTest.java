package com.aiworker.sop.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.dto.SopValidationResult;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SopGraphValidatorTest {

    private final SopGraphValidator validator = new SopGraphValidator();

    @Test
    @DisplayName("accepts a linear two-node flow")
    void acceptsLinearFlow() {
        SopGraph graph = graph(
                node("start", "收集信息"),
                node("done", "完成"));
        graph.setEdges(List.of(edge("start", "done")));

        SopValidationResult result = validator.validate(graph);

        assertThat(result.valid()).isTrue();
        assertThat(result.errors()).isEmpty();
    }

    @Test
    @DisplayName("rejects unreachable nodes and missing terminals")
    void rejectsBrokenGraph() {
        SopGraph graph = graph(
                node("start", "开始"),
                node("orphan", "孤岛"),
                node("done", "结束"));
        graph.setEdges(List.of(edge("start", "done")));
        graph.setTerminalNodeIds(List.of("missing"));

        SopValidationResult result = validator.validate(graph);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors())
                .anyMatch(e -> e.contains("不可达"))
                .anyMatch(e -> e.contains("terminalNodeIds"));
    }

    @Test
    @DisplayName("rejects a node that cannot reach a terminal")
    void rejectsNonTerminatingNode() {
        SopGraph graph = graph(
                node("start", "开始"),
                node("loop", "死循环"));
        graph.setEdges(List.of(
                edge("start", "loop"),
                edge("loop", "loop")));
        graph.setTerminalNodeIds(List.of("start"));

        SopValidationResult result = validator.validate(graph);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).anyMatch(e -> e.contains("无法到达任何终止节点"));
    }

    @Test
    @DisplayName("handoff is an implicit terminal and needs no outgoing edge")
    void handoffIsImplicitTerminal() {
        SopNode start = node("start", "开始");
        SopNode handoff = node("handoff", "转人工");
        handoff.setType("handoff");
        SopNode done = node("done", "完成");
        SopGraph graph = graph(start, handoff, done);
        graph.setTerminalNodeIds(List.of("done"));
        graph.setEdges(List.of(edge("start", "handoff"), edge("start", "done")));

        SopValidationResult result = validator.validate(graph);

        assertThat(result.valid()).isTrue();
    }

    @Test
    @DisplayName("subflow node requires subSopId")
    void subflowRequiresChild() {
        SopNode subflow = node("child", "子流程");
        subflow.setType("subflow");
        SopGraph graph = graph(subflow, node("done", "结束"));
        graph.setEdges(List.of(edge("child", "done")));
        graph.setStartNodeId("child");

        SopValidationResult result = validator.validate(graph);

        assertThat(result.valid()).isFalse();
        assertThat(result.errors()).anyMatch(e -> e.contains("subSopId"));
    }

    private SopGraph graph(SopNode... nodes) {
        SopGraph graph = new SopGraph();
        graph.setNodes(new ArrayList<>(List.of(nodes)));
        graph.setStartNodeId(nodes.length > 0 ? nodes[0].getNodeId() : null);
        graph.setTerminalNodeIds(List.of(nodes[nodes.length - 1].getNodeId()));
        return graph;
    }

    private SopNode node(String id, String name) {
        SopNode node = new SopNode();
        node.setNodeId(id);
        node.setName(name);
        node.setInstruction("do " + name);
        return node;
    }

    private SopEdge edge(String from, String to) {
        SopEdge edge = new SopEdge();
        edge.setFrom(from);
        edge.setTo(to);
        return edge;
    }
}