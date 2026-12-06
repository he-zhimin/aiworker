package com.aiworker.sop.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.model.SopBranchEntity;
import com.aiworker.sop.model.SopBranchVersionEntity;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.repository.SopBranchMapper;
import com.aiworker.sop.repository.SopBranchVersionMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SopBranchServiceTest {

    private SopBranchMapper branchMapper;
    private SopBranchVersionMapper versionMapper;
    private SopService sopService;
    private SopBranchService service;

    @BeforeEach
    void setUp() {
        branchMapper = mock(SopBranchMapper.class);
        versionMapper = mock(SopBranchVersionMapper.class);
        sopService = mock(SopService.class);
        when(versionMapper.selectOne(any())).thenReturn(null);
        service = new SopBranchService(branchMapper, versionMapper, sopService,
                new SopGraphValidator(), new ObjectMapper());
    }

    @Test
    @DisplayName("creates a branch as a copy of the published master")
    void createsBranch() {
        when(sopService.require(1L, 1L)).thenReturn(master());
        when(branchMapper.selectOne(any())).thenReturn(null);
        when(branchMapper.insert(any(SopBranchEntity.class))).thenAnswer(inv -> {
            ((SopBranchEntity) inv.getArgument(0)).setId(50L);
            return 1;
        });

        SopBranchEntity branch = service.ensureBranch(1L, 7L, 1L, 9L);

        assertThat(branch.getSopId()).isEqualTo(1L);
        assertThat(branch.getAgentId()).isEqualTo(7L);
        assertThat(branch.getHeadVersion()).isEqualTo("1.0.0");
        assertThat(branch.getSyncState()).isEqualTo(SopBranchService.SYNCED);
        verify(branchMapper).insert(any(SopBranchEntity.class));
        verify(versionMapper).insert(any(SopBranchVersionEntity.class));
    }

    @Test
    @DisplayName("editing a branch bumps its version and marks it diverged")
    void updatesBranch() {
        SopBranchEntity branch = branch();
        when(branchMapper.selectById(50L)).thenReturn(branch);

        SopBranchEntity updated = service.updateBranch(50L, 1L, "自定义投诉流程", "desc",
                graph(), List.of("投诉"), "edit");

        assertThat(updated.getHeadVersion()).isEqualTo("1.0.3");
        assertThat(updated.getSyncState()).isEqualTo(SopBranchService.DIVERGED);
        assertThat(updated.getName()).isEqualTo("自定义投诉流程");
        verify(branchMapper).updateById(branch);
        verify(versionMapper).insert(any(SopBranchVersionEntity.class));
    }

    @Test
    @DisplayName("effective SOP uses branch content for its agent")
    void effectiveProjection() {
        when(sopService.listPublishedForAgent(1L, 7L)).thenReturn(List.of(master()));
        when(branchMapper.selectList(any())).thenReturn(List.of(branch()));

        List<SopBranchService.EffectiveSop> effective = service.listEffectivePublished(1L, 7L);

        assertThat(effective).hasSize(1);
        assertThat(effective.get(0).sop().getName()).isEqualTo("员工自定义投诉流程");
        assertThat(effective.get(0).sop().getVersion()).isEqualTo("1.0.2");
        assertThat(effective.get(0).branchId()).isEqualTo(50L);
    }

    @Test
    @DisplayName("promoting a branch updates the master and syncs the branch")
    void promotesBranch() {
        SopBranchEntity branch = branch();
        when(branchMapper.selectById(50L)).thenReturn(branch);
        when(sopService.require(1L, 1L)).thenReturn(master());
        SopEntity promoted = master();
        promoted.setVersion("1.0.2");
        when(sopService.updateFromBranch(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(promoted);

        SopEntity result = service.promoteBranch(50L, 1L, 9L);

        assertThat(result.getVersion()).isEqualTo("1.0.2");
        assertThat(branch.getBaseVersion()).isEqualTo("1.0.2");
        assertThat(branch.getHeadVersion()).isEqualTo("1.0.2");
        assertThat(branch.getSyncState()).isEqualTo(SopBranchService.SYNCED);
    }

    @Test
    @DisplayName("rolling back restores a branch snapshot")
    void rollbackBranch() {
        SopBranchEntity branch = branch();
        when(branchMapper.selectById(50L)).thenReturn(branch);
        SopBranchVersionEntity snapshot = new SopBranchVersionEntity();
        snapshot.setVersion("1.0.0");
        snapshot.setName("旧分支内容");
        snapshot.setGraphJson("{\"startNodeId\":\"a\"}");
        snapshot.setTriggerIntentsJson("[\"旧触发\"]");
        when(versionMapper.selectOne(any())).thenReturn(snapshot);

        SopBranchEntity restored = service.rollbackBranch(50L, "1.0.0", 1L);

        assertThat(restored.getName()).isEqualTo("旧分支内容");
        assertThat(restored.getHeadVersion()).isEqualTo("1.0.0");
        assertThat(restored.getSyncState()).isEqualTo(SopBranchService.DIVERGED);
    }

    private SopEntity master() {
        SopEntity sop = new SopEntity();
        sop.setId(1L);
        sop.setWorkspaceId(1L);
        sop.setName("投诉处理");
        sop.setDescription("主版本");
        sop.setVersion("1.0.0");
        sop.setStatus(SopService.STATUS_PUBLISHED);
        sop.setGraphJson("{\"startNodeId\":\"collect\",\"terminalNodeIds\":[\"done\"],"
                + "\"nodes\":[{\"nodeId\":\"collect\",\"name\":\"收集\"},{\"nodeId\":\"done\",\"name\":\"完成\"}],"
                + "\"edges\":[{\"from\":\"collect\",\"to\":\"done\"}]}");
        sop.setTriggerIntentsJson("[\"投诉\"]");
        return sop;
    }

    private SopBranchEntity branch() {
        SopBranchEntity branch = new SopBranchEntity();
        branch.setId(50L);
        branch.setWorkspaceId(1L);
        branch.setAgentId(7L);
        branch.setSopId(1L);
        branch.setName("员工自定义投诉流程");
        branch.setDescription("员工分支");
        branch.setBaseVersion("1.0.0");
        branch.setHeadVersion("1.0.2");
        branch.setSyncState(SopBranchService.SYNCED);
        branch.setStatus(SopBranchService.ACTIVE);
        branch.setGraphJson("{\"startNodeId\":\"collect\",\"terminalNodeIds\":[\"done\"],"
                + "\"nodes\":[{\"nodeId\":\"collect\",\"name\":\"收集\"},{\"nodeId\":\"done\",\"name\":\"完成\"}],"
                + "\"edges\":[{\"from\":\"collect\",\"to\":\"done\"}]}");
        branch.setTriggerIntentsJson("[\"投诉\"]");
        return branch;
    }

    private SopGraph graph() {
        SopNode a = new SopNode();
        a.setNodeId("collect");
        a.setName("收集");
        SopNode b = new SopNode();
        b.setNodeId("done");
        b.setName("完成");
        com.aiworker.sop.dto.SopEdge edge = new com.aiworker.sop.dto.SopEdge();
        edge.setFrom("collect");
        edge.setTo("done");
        SopGraph graph = new SopGraph();
        graph.setStartNodeId("collect");
        graph.setTerminalNodeIds(List.of("done"));
        graph.setNodes(List.of(a, b));
        graph.setEdges(List.of(edge));
        return graph;
    }
}