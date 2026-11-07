package com.aiworker.planning.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.planning.model.SubPlanEntity;
import com.aiworker.planning.repository.PlanMapper;
import com.aiworker.planning.repository.SubPlanMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P0-2 步骤一：SubPlan 依赖与结构化产物传递测试。
 *
 * <p>验证 PlanningService 新增的三个方法：依赖序列化、产物序列化/清空、按依赖
 * 清单精确聚合上游产物（而非最近 N 条启发式）。
 */
@SuppressWarnings("unchecked")
class PlanningServiceArtifactsTest {

    private SubPlanMapper subPlanMapper;
    private PlanningService service;

    @BeforeEach
    void setUp() {
        subPlanMapper = mock(SubPlanMapper.class);
        service = new PlanningService(mock(PlanMapper.class), subPlanMapper);
    }

    private SubPlanEntity step(int index, String status) {
        SubPlanEntity e = new SubPlanEntity();
        e.setId((long) (index + 1));
        e.setPlanId(1L);
        e.setStepIndex(index);
        e.setStatus(status);
        return e;
    }

    @Test
    @DisplayName("updateSubPlanDependencies 把依赖清单序列化为 JSON 数组")
    void dependenciesSerializeToJsonArray() {
        SubPlanEntity sub = step(3, "pending");
        when(subPlanMapper.selectOne(any(Wrapper.class))).thenReturn(sub);

        service.updateSubPlanDependencies(1L, 3, List.of(0, 1, 2));

        verify(subPlanMapper).updateById(sub);
        assertEquals("[0,1,2]", sub.getDependencies());
    }

    @Test
    @DisplayName("updateSubPlanArtifacts 把产物 Map 序列化为 JSON 对象")
    void artifactsSerializeToJsonObject() {
        SubPlanEntity sub = step(1, "completed");
        when(subPlanMapper.selectOne(any(Wrapper.class))).thenReturn(sub);

        service.updateSubPlanArtifacts(1L, 1, Map.of("file", "build/app.jar", "hits", 42));

        verify(subPlanMapper).updateById(sub);
        assertTrue(sub.getOutputArtifacts().contains("\"file\""));
        assertTrue(sub.getOutputArtifacts().contains("build/app.jar"));
        assertTrue(sub.getOutputArtifacts().contains("42"));
    }

    @Test
    @DisplayName("updateSubPlanArtifacts 传空 map 时清空产物")
    void emptyArtifactsClearsColumn() {
        SubPlanEntity sub = step(1, "completed");
        sub.setOutputArtifacts("{\"old\":\"value\"}");
        when(subPlanMapper.selectOne(any(Wrapper.class))).thenReturn(sub);

        service.updateSubPlanArtifacts(1L, 1, Map.of());

        assertEquals(null, sub.getOutputArtifacts());
    }

    @Test
    @DisplayName("collectUpstreamArtifacts 按依赖清单聚合上游结构化产物")
    void collectUpstreamAggregatesDependencyArtifacts() {
        // 查询顺序：getSubPlan(planId=1, stepIndex=2) → 当前行; 然后依赖 0、1。
        SubPlanEntity current = step(2, "running");
        current.setDependencies("[0,1]");
        SubPlanEntity dep0 = step(0, "completed");
        dep0.setOutputArtifacts("{\"file\":\"build/app.jar\"}");
        SubPlanEntity dep1 = step(1, "completed");
        dep1.setOutputArtifacts("{\"stats\":{\"lines\":120}}");

        // Mockito 无法按 wrapper 内容区分同一查询，改为顺序返回：
        // 第一次查 current，每次 getSubPlan 迭代对应依赖步骤。
        when(subPlanMapper.selectOne(any(Wrapper.class)))
                .thenReturn(current, dep0, dep1);

        String digest = service.collectUpstreamArtifacts(1L, 2);

        assertTrue(digest.contains("#1"), "should list step 0's artifact");
        assertTrue(digest.contains("build/app.jar"));
        assertTrue(digest.contains("#2"), "should list step 1's artifact");
        assertTrue(digest.contains("120"));
    }

    @Test
    @DisplayName("无结构化产物时 collectUpstreamArtifacts 回退到自由文本 result")
    void collectUpstreamFallsBackToResultText() {
        SubPlanEntity current = step(2, "running");
        current.setDependencies("[0]");
        SubPlanEntity dep0 = step(0, "completed");
        dep0.setResult("生成了接口文档 doc.md");

        when(subPlanMapper.selectOne(any(Wrapper.class)))
                .thenReturn(current, dep0);

        String digest = service.collectUpstreamArtifacts(1L, 2);

        assertTrue(digest.contains("#1"));
        assertTrue(digest.contains("doc.md"));
    }

    @Test
    @DisplayName("依赖包含自身时 collectUpstreamArtifacts 跳过，避免自引用")
    void collectUpstreamSkipsSelfReference() {
        SubPlanEntity current = step(1, "running");
        current.setDependencies("[0,1]"); // 1 是自身
        SubPlanEntity dep0 = step(0, "completed");
        dep0.setOutputArtifacts("{\"a\":\"1\"}");

        when(subPlanMapper.selectOne(any(Wrapper.class)))
                .thenReturn(current, dep0);

        String digest = service.collectUpstreamArtifacts(1L, 1);

        assertTrue(digest.contains("#1"));
        verify(subPlanMapper, never()).updateById(any(SubPlanEntity.class));
    }
}