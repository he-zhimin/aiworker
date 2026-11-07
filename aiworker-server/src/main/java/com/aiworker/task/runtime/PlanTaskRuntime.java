package com.aiworker.task.runtime;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.planning.model.PlanEntity;
import com.aiworker.planning.model.SubPlanEntity;
import com.aiworker.planning.repository.PlanMapper;
import com.aiworker.planning.repository.SubPlanMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link TaskRuntime} over a plan-execute run: {@code aiworker_plan} +
 * {@code aiworker_sub_plan} translated into a unified task graph.
 *
 * <p>Dependencies are stored per step as a JSON array of step indexes (P0-2
 * 步骤一); they are surfaced as {@code step-<index>} node ids so the graph is
 * self-contained regardless of storage layout.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PlanTaskRuntime implements TaskRuntime {

    public static final String SOURCE_TYPE = "plan";

    private final PlanMapper planMapper;
    private final SubPlanMapper subPlanMapper;

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public TaskGraphView load(Long planId) {
        if (planId == null) {
            throw new IllegalArgumentException("planId is required");
        }
        PlanEntity plan = planMapper.selectById(planId);
        if (plan == null) {
            throw new IllegalArgumentException("plan not found: " + planId);
        }
        List<SubPlanEntity> steps = subPlanMapper.selectList(
                new LambdaQueryWrapper<SubPlanEntity>()
                        .eq(SubPlanEntity::getPlanId, planId)
                        .orderByAsc(SubPlanEntity::getStepIndex));

        List<TaskNodeView> nodes = new ArrayList<>(steps.size());
        for (SubPlanEntity step : steps) {
            List<String> dependsOn = new ArrayList<>();
            for (Integer dep : parseDependencyIndexes(step.getDependencies())) {
                if (dep != null && dep != step.getStepIndex()) {
                    dependsOn.add(nodeId(dep));
                }
            }
            String payload = (step.getOutputArtifacts() != null && !step.getOutputArtifacts().isBlank())
                    ? step.getOutputArtifacts()
                    : step.getResult();
            nodes.add(new TaskNodeView(
                    nodeId(step.getStepIndex()),
                    step.getStepIndex() + 1,
                    step.getDescription(),
                    step.getStatus(),
                    dependsOn,
                    payload,
                    step.getAssignedAgentId()));
        }
        return new TaskGraphView(SOURCE_TYPE, planId, plan.getGoal(), plan.getStatus(), nodes);
    }

    private static String nodeId(int stepIndex) {
        return "step-" + stepIndex;
    }

    private static List<Integer> parseDependencyIndexes(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return JSONUtil.toList(json, Integer.class);
        } catch (Exception e) {
            log.warn("[PlanTaskRuntime] failed to parse dependencies '{}': {}", json, e.getMessage());
            return Collections.emptyList();
        }
    }
}