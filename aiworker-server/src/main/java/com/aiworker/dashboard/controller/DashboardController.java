package com.aiworker.dashboard.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import com.aiworker.common.result.R;
import com.aiworker.cron.model.CronJobEntity;
import com.aiworker.cron.repository.CronJobMapper;
import com.aiworker.dashboard.model.CronJobRunEntity;
import com.aiworker.dashboard.service.CronJobRunService;
import com.aiworker.dashboard.service.DashboardService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;

import java.util.List;
import java.util.Map;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Dashboard 统计接口
 *
 * @author aiworker Team
 */
@Tag(name = "Dashboard")
@RestController
@RequestMapping("/api/v1/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;
    private final CronJobRunService cronJobRunService;
    private final CronJobMapper cronJobMapper;

    @Operation(summary = "获取概览统计")
    @GetMapping("/overview")
    @RequireWorkspaceRole("member")
    public R<Map<String, Object>> overview(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(dashboardService.getOverview(workspaceId));
    }

    @Operation(summary = "获取日用量趋势")
    @GetMapping("/trend")
    @RequireWorkspaceRole("member")
    public R<List<Map<String, Object>>> trend(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(defaultValue = "30") int days) {
        return R.ok(dashboardService.getTrend(workspaceId, Math.min(days, 90)));
    }

    @Operation(summary = "获取 CronJob 执行历史")
    @GetMapping("/cron-runs/{cronJobId}")
    @RequireWorkspaceRole("member")
    public R<List<CronJobRunEntity>> cronJobRuns(
            @PathVariable Long cronJobId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(defaultValue = "20") int limit) {
        // Verify the cron job belongs to the caller's workspace. Checked
        // against the job's own workspace_id so agent-less system jobs
        // (e.g. wiki_process) verify the same way as agent-bound jobs.
        CronJobEntity job = cronJobMapper.selectById(cronJobId);
        if (job != null && job.getWorkspaceId() != null) {
            long wsId = WorkspaceDefaults.orDefault(workspaceId);
            if (!job.getWorkspaceId().equals(wsId)) {
                throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
            }
        }
        return R.ok(cronJobRunService.listByJobId(cronJobId, Math.min(limit, 100)));
    }

    @Operation(summary = "获取最近执行记录（当前 workspace 关联的 CronJob）")
    @GetMapping("/cron-runs")
    @RequireWorkspaceRole("member")
    public R<List<CronJobRunEntity>> recentRuns(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(defaultValue = "20") int limit) {
        long wsId = WorkspaceDefaults.orDefault(workspaceId);
        return R.ok(cronJobRunService.listRecentByWorkspace(wsId, Math.min(limit, 100)));
    }
}
