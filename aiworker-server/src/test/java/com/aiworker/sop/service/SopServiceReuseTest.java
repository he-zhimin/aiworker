package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.model.SopRevisionEntity;
import com.aiworker.sop.repository.SopMapper;
import com.aiworker.sop.repository.SopRevisionMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SopServiceReuseTest {

    private SopMapper sopMapper;
    private SopRevisionMapper revisionMapper;
    private SopService service;

    @BeforeEach
    void setUp() {
        sopMapper = mock(SopMapper.class);
        revisionMapper = mock(SopRevisionMapper.class);
        when(revisionMapper.selectOne(any())).thenReturn(null);
        service = new SopService(sopMapper, revisionMapper, new SopGraphValidator(), new ObjectMapper());
    }

    @Test
    @DisplayName("duplicate clones graph/triggers into a new draft and snapshots it")
    void duplicateCreatesDraft() {
        SopEntity source = sop(1L, "投诉处理", "published", "1.0.0");
        when(sopMapper.selectById(1L)).thenReturn(source);
        when(sopMapper.selectCount(any())).thenReturn(0L);
        when(sopMapper.insert(any(SopEntity.class))).thenAnswer(invocation -> {
            ((SopEntity) invocation.getArgument(0)).setId(99L);
            return 1;
        });

        SopEntity copy = service.duplicate(1L, 1L, null, 7L);

        assertThat(copy.getName()).isEqualTo("投诉处理 (副本)");
        assertThat(copy.getStatus()).isEqualTo(SopService.STATUS_DRAFT);
        assertThat(copy.getVersion()).isEqualTo("1.0.0");
        assertThat(copy.getGraphJson()).isEqualTo(source.getGraphJson());
        verify(revisionMapper).insert(any(SopRevisionEntity.class));
    }

    @Test
    @DisplayName("editing a published SOP bumps the patch version and returns to draft")
    void updatePublishedBumpsVersion() {
        SopEntity source = sop(1L, "投诉处理", "published", "1.0.0");
        when(sopMapper.selectById(1L)).thenReturn(source);

        SopEntity updated = service.update(1L, 1L, null, "新描述", null, null);

        assertThat(updated.getVersion()).isEqualTo("1.0.1");
        assertThat(updated.getStatus()).isEqualTo(SopService.STATUS_DRAFT);
        verify(sopMapper).updateById(source);
        verify(revisionMapper).insert(any(SopRevisionEntity.class));
    }

    @Test
    @DisplayName("rollback restores a snapshot and forces draft status")
    void rollbackRestoresSnapshot() {
        SopEntity live = sop(1L, "投诉处理", "published", "1.0.2");
        when(sopMapper.selectById(1L)).thenReturn(live);
        SopRevisionEntity revision = new SopRevisionEntity();
        revision.setSopId(1L);
        revision.setVersion("1.0.0");
        revision.setName("旧版投诉处理");
        revision.setDescription("旧描述");
        revision.setGraphJson("{\"startNodeId\":\"a\"}");
        revision.setTriggerIntentsJson("[\"投诉\"]");
        revision.setStatus("published");
        when(revisionMapper.selectOne(any())).thenReturn(revision);

        SopEntity restored = service.rollback(1L, "1.0.0", 1L);

        assertThat(restored.getName()).isEqualTo("旧版投诉处理");
        assertThat(restored.getVersion()).isEqualTo("1.0.0");
        assertThat(restored.getGraphJson()).contains("startNodeId");
        assertThat(restored.getStatus()).isEqualTo(SopService.STATUS_DRAFT);
        verify(sopMapper).updateById(live);
    }

    @Test
    @DisplayName("create falls back to graph metadata for StaffDeck-style payloads")
    void createUsesGraphMetadata() {
        when(sopMapper.insert(any(SopEntity.class))).thenAnswer(invocation -> {
            ((SopEntity) invocation.getArgument(0)).setId(77L);
            return 1;
        });

        SopGraph graph = new SopGraph();
        graph.setName("图内流程名");
        graph.setDescription("图内描述");
        graph.setTriggerIntents(java.util.List.of("退款", "退单"));
        graph.setStartNodeId("collect");
        graph.setTerminalNodeIds(java.util.List.of("done"));
        SopNode start = new SopNode();
        start.setNodeId("collect");
        start.setName("收集");
        start.setInstruction("do");
        SopNode done = new SopNode();
        done.setNodeId("done");
        done.setType("terminal");
        done.setName("完成");
        graph.setNodes(java.util.List.of(start, done));
        SopEdge edge = new SopEdge();
        edge.setFrom("collect");
        edge.setTo("done");
        graph.setEdges(java.util.List.of(edge));

        SopEntity created = service.create(1L, null, "", "", graph, null, null);

        assertThat(created.getName()).isEqualTo("图内流程名");
        assertThat(created.getDescription()).isEqualTo("图内描述");
        assertThat(created.getTriggerIntentsJson()).contains("退款").contains("退单");
    }

    private SopEntity sop(Long id, String name, String status, String version) {
        SopEntity sop = new SopEntity();
        sop.setId(id);
        sop.setWorkspaceId(1L);
        sop.setName(name);
        sop.setDescription("描述");
        sop.setStatus(status);
        sop.setVersion(version);
        sop.setGraphJson("{\"startNodeId\":\"collect\"}");
        sop.setTriggerIntentsJson("[\"投诉\"]");
        return sop;
    }
}