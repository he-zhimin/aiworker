package com.aiworker.planning.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.planning.model.PlanEntity;
import com.aiworker.planning.service.PlanningService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;

import java.util.List;

/**
 * 任务规划接口
 *
 * @author aiworker Team
 */
@Tag(name = "任务规划")
@RestController
@RequestMapping("/api/v1/plans")
@RequiredArgsConstructor
public class PlanningController {

    private final PlanningService planningService;
    private final AgentScopeGuard agentScopeGuard;

    @Operation(summary = "获取计划列表（带 agentId 则按员工，否则跨员工取最近 N 条）")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<PlanEntity>> list(@RequestParam(required = false) String agentId,
                                    @RequestParam(required = false, defaultValue = "100") int limit) {
        if (agentId != null && !agentId.isBlank()) {
            agentScopeGuard.require(parseAgentId(agentId));
            return R.ok(planningService.listPlansByAgent(agentId.trim()));
        }
        return R.ok(planningService.listRecentPlans(limit, agentScopeGuard.visibleAgentIds()));
    }

    @Operation(summary = "获取计划详情（含步骤）")
    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<PlanEntity> getPlan(@PathVariable Long id) {
        PlanEntity plan = planningService.getPlanWithSteps(id);
        if (plan != null && plan.getAgentId() != null && !plan.getAgentId().isBlank()) {
            agentScopeGuard.requireRef(plan.getAgentId());
        }
        return R.ok(plan);
    }

    private Long parseAgentId(String raw) {
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw new aiworkerException(400, "agentId 必须是数字");
        }
    }
}
