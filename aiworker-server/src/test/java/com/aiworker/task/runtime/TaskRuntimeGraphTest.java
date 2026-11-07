package com.aiworker.task.runtime;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.planning.model.PlanEntity;
import com.aiworker.planning.model.SubPlanEntity;
import com.aiworker.planning.repository.PlanMapper;
import com.aiworker.planning.repository.SubPlanMapper;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.repository.AgentTeamMapper;
import com.aiworker.team.repository.TeamTaskMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * P0-2 步骤三：统一任务图适配器测试。
 *
 * <p>验证 plan / team 两种存储被投影成同一 {@link TaskGraphView} 形状：
 * 节点、依赖边、产物字段，以及 registry 的来源路由。
 */
@SuppressWarnings("unchecked")
class TaskRuntimeGraphTest {

    private static SubPlanEntity step(int index, String status, String deps, String artifacts) {
        SubPlanEntity s = new SubPlanEntity();
        s.setPlanId(7L);
        s.setStepIndex(index);
        s.setDescription("step " + index);
        s.setStatus(status);
        s.setDependencies(deps);
        s.setOutputArtifacts(artifacts);
        return s;
    }

    @Test
    @DisplayName("plan → 统一图：节点 id、依赖边、产物正确投影")
    void planGraphProjection() {
        PlanMapper planMapper = mock(PlanMapper.class);
        SubPlanMapper subMapper = mock(SubPlanMapper.class);
        PlanEntity plan = new PlanEntity();
        plan.setId(7L);
        plan.setGoal("ship feature");
        plan.setStatus("running");
        when(planMapper.selectById(7L)).thenReturn(plan);
        when(subMapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                step(0, "completed", null, "{\"file\":\"a.txt\"}"),
                step(1, "completed", "[0]", "{\"file\":\"b.txt\"}")));

        TaskGraphView g = new PlanTaskRuntime(planMapper, subMapper).load(7L);

        assertEquals("plan", g.sourceType());
        assertEquals(7L, g.ownerId());
        assertEquals("ship feature", g.goal());
        assertEquals(2, g.nodes().size());
        assertEquals("step-0", g.nodes().get(0).nodeId());
        assertEquals(1, g.nodes().get(0).position());
        assertTrue(g.nodes().get(0).dependsOn().isEmpty());
        assertEquals("{\"file\":\"a.txt\"}", g.nodes().get(0).artifactPayload());
        assertEquals(List.of("step-0"), g.nodes().get(1).dependsOn());
        assertEquals(2, g.nodes().get(1).position());
    }

    @Test
    @DisplayName("plan step 自依赖被排除")
    void planGraphSkipsSelfDependency() {
        PlanMapper planMapper = mock(PlanMapper.class);
        SubPlanMapper subMapper = mock(SubPlanMapper.class);
        PlanEntity plan = new PlanEntity();
        plan.setId(8L);
        when(planMapper.selectById(8L)).thenReturn(plan);
        when(subMapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                planStep(0, "[0,1]", "done")));

        TaskGraphView g = new PlanTaskRuntime(planMapper, subMapper).load(8L);

        assertEquals(List.of("step-1"), g.nodes().get(0).dependsOn());
    }

    @Test
    @DisplayName("team → 统一图：blockedBy 映射为 dependsOn")
    void teamGraphProjection() {
        TeamTaskMapper taskMapper = mock(TeamTaskMapper.class);
        AgentTeamMapper teamMapper = mock(AgentTeamMapper.class);
        AgentTeamEntity team = new AgentTeamEntity();
        team.setId(3L);
        team.setName("content team");
        team.setStatus("active");
        when(teamMapper.selectById(3L)).thenReturn(team);

        TeamTaskEntity t1 = new TeamTaskEntity();
        t1.setId(100L);
        t1.setTeamId(3L);
        t1.setTaskNumber(1);
        t1.setSubject("draft");
        t1.setStatus("completed");
        TeamTaskEntity t2 = new TeamTaskEntity();
        t2.setId(101L);
        t2.setTeamId(3L);
        t2.setTaskNumber(2);
        t2.setSubject("review");
        t2.setStatus("pending");
        t2.setBlockedBy("[100]");
        when(taskMapper.selectList(any(Wrapper.class))).thenReturn(List.of(t1, t2));

        TaskGraphView g = new TeamTaskRuntime(taskMapper, teamMapper).load(3L);

        assertEquals("team", g.sourceType());
        assertEquals("content team", g.goal());
        assertEquals("100", g.nodes().get(0).nodeId());
        assertEquals("101", g.nodes().get(1).nodeId());
        assertEquals(List.of("100"), g.nodes().get(1).dependsOn());
    }

    @Test
    @DisplayName("registry 按来源路由，未知来源抛异常")
    void registryRoutesAndRejectsUnknown() {
        TaskRuntime plan = new PlanTaskRuntime(mock(PlanMapper.class), mock(SubPlanMapper.class));
        TaskRuntime team = new TeamTaskRuntime(mock(TeamTaskMapper.class), mock(AgentTeamMapper.class));
        TaskRuntimeRegistry registry = new TaskRuntimeRegistry(List.of(plan, team));

        assertEquals(List.of("plan", "team"), registry.supportedSources());
        assertThrows(IllegalArgumentException.class,
                () -> registry.snapshot("unknown", 1L));
    }

    @Test
    @DisplayName("不存在的 owner 抛 IllegalArgumentException")
    void missingOwnerThrows() {
        PlanMapper planMapper = mock(PlanMapper.class);
        when(planMapper.selectById(99L)).thenReturn(null);
        PlanTaskRuntime runtime = new PlanTaskRuntime(planMapper, mock(SubPlanMapper.class));

        assertThrows(IllegalArgumentException.class, () -> runtime.load(99L));
    }

    private static SubPlanEntity planStep(int index, String deps, String status) {
        SubPlanEntity s = new SubPlanEntity();
        s.setPlanId(8L);
        s.setStepIndex(index);
        s.setDescription("s" + index);
        s.setStatus(status);
        s.setDependencies(deps);
        return s;
    }
}