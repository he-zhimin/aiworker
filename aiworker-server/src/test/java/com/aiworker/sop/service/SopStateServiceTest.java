package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.model.ConversationSopStateEntity;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.repository.ConversationSopStateMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SopStateServiceTest {

    private ConversationSopStateMapper stateMapper;
    private SopService sopService;
    private SopStateService service;

    @BeforeEach
    void setUp() {
        stateMapper = mock(ConversationSopStateMapper.class);
        sopService = mock(SopService.class);
        service = new SopStateService(stateMapper, sopService, new ObjectMapper());
    }

    @Test
    @DisplayName("advances to a direct successor and merges slots")
    void advancesAndMergesSlots() {
        ConversationSopStateEntity state = state("start");
        when(stateMapper.selectOne(any())).thenReturn(state);
        when(sopService.get(1L)).thenReturn(sop());
        when(sopService.parseGraph(any())).thenReturn(graph());

        SopStateService.AdvanceResult result =
                service.advance("conv-1", "done", Map.of("order_id", "123"));

        assertThat(result.ok()).isTrue();
        assertThat(state.getNodeId()).isEqualTo("done");
        assertThat(state.getStatus()).isEqualTo(SopStateService.STATUS_COMPLETED);
        assertThat(state.getSlotsJson()).contains("order_id").contains("123");
        verify(stateMapper).updateById(state);
    }

    @Test
    @DisplayName("rejects a jump to a non-adjacent node")
    void rejectsJump() {
        when(stateMapper.selectOne(any())).thenReturn(state("start"));
        when(sopService.get(1L)).thenReturn(sop());
        SopGraph withSibling = graph();
        SopNode other = new SopNode();
        other.setNodeId("other");
        other.setName("旁支");
        withSibling.setNodes(List.of(withSibling.getNodes().get(0),
                withSibling.getNodes().get(1), other));
        when(sopService.parseGraph(any())).thenReturn(withSibling);

        SopStateService.AdvanceResult result =
                service.advance("conv-1", "other", Map.of());

        assertThat(result.ok()).isFalse();
        assertThat(result.message()).contains("直接后继");
    }

    @Test
    @DisplayName("renders current node context with slots and successors")
    void rendersContext() {
        when(stateMapper.selectOne(any())).thenReturn(state("start"));
        when(sopService.get(1L)).thenReturn(sop());
        when(sopService.parseGraph(any())).thenReturn(graph());

        String context = service.renderContext("conv-1");

        assertThat(context)
                .contains("<active-sop>")
                .contains("订单取消")
                .contains("收集订单")
                .contains("done")
                .contains("允许工具")
                .contains("知识范围")
                .contains("rules/refund-limit")
                .contains("sop_advance");
    }

    @Test
    @DisplayName("returns the node tool allowlist, null when unrestricted")
    void allowedTools() {
        ConversationSopStateEntity state = state("start");
        when(stateMapper.selectOne(any())).thenReturn(state);
        when(sopService.get(1L)).thenReturn(sop());

        SopGraph graph = graph();
        graph.getNodes().get(0).setAllowedTools(List.of("order_lookup"));
        graph.getNodes().get(0).setAllowedActions(List.of("call_tool:order_cancel"));
        com.aiworker.sop.dto.SopCapabilityRefs refs = new com.aiworker.sop.dto.SopCapabilityRefs();
        refs.setToolIds(List.of("capability_tool"));
        graph.getNodes().get(0).setCapabilityRefs(refs);
        when(sopService.parseGraph(any())).thenReturn(graph);

        assertThat(service.allowedToolNames("conv-1"))
                .containsExactlyInAnyOrder("order_lookup", "order_cancel", "capability_tool");
    }

    @Test
    @DisplayName("no state -> empty optional")
    void noState() {
        when(stateMapper.selectOne(any())).thenReturn(null);
        assertThat(service.load("conv-1")).isEqualTo(Optional.empty());
    }

    private ConversationSopStateEntity state(String nodeId) {
        ConversationSopStateEntity state = new ConversationSopStateEntity();
        state.setId(5L);
        state.setConversationId("conv-1");
        state.setWorkspaceId(1L);
        state.setSopId(1L);
        state.setNodeId(nodeId);
        state.setStatus(SopStateService.STATUS_ACTIVE);
        state.setSlotsJson("{}");
        return state;
    }

    private SopEntity sop() {
        SopEntity sop = new SopEntity();
        sop.setId(1L);
        sop.setName("订单取消");
        sop.setWorkspaceId(1L);
        return sop;
    }

    private SopGraph graph() {
        SopNode start = new SopNode();
        start.setNodeId("start");
        start.setName("收集订单");
        start.setInstruction("向用户收集订单号");
        start.setAllowedTools(List.of("wiki_search_pages"));
        start.setKnowledgeScope(Map.of("kbId", "1", "concepts", List.of("rules/refund-limit")));
        SopNode done = new SopNode();
        done.setNodeId("done");
        done.setName("完成");
        SopEdge edge = new SopEdge();
        edge.setFrom("start");
        edge.setTo("done");
        SopGraph graph = new SopGraph();
        graph.setStartNodeId("start");
        graph.setTerminalNodeIds(List.of("done"));
        graph.setNodes(List.of(start, done));
        graph.setEdges(List.of(edge));
        return graph;
    }
}