package com.aiworker.taskboard.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.taskboard.model.TaskBoardItemEntity;
import com.aiworker.taskboard.model.TaskBoardQuery;
import com.aiworker.taskboard.service.TaskBoardService;
import com.aiworker.taskboard.source.TeamTaskSourceAdapter;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Admin REST surface for the unified task board.
 *
 * <p>Aggregates team tasks, live conversations, workflow runs and trigger runs
 * into one filterable stream. Long ids serialize as JSON strings (global
 * Jackson config), matching the rest of the admin API.
 *
 * @author aiworker Team
 */
@Tag(name = "统一任务看板")
@RestController
@RequestMapping("/api/v1/task-board")
@RequiredArgsConstructor
public class TaskBoardController {

    private final TaskBoardService boardService;
    private final TeamTaskSourceAdapter teamTaskSource;
    private final AgentScopeGuard agentScopeGuard;

    @Operation(summary = "看板列表")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<TaskBoardItemEntity>> list(
            @RequestParam(required = false) String sources,
            @RequestParam(required = false) String statuses,
            @RequestParam(required = false) Long agentId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {

        TaskBoardQuery query = new TaskBoardQuery();
        query.setWorkspaceId(currentWorkspaceId());
        query.setSourceTypes(split(sources));
        query.setStatuses(split(statuses));
        query.setAgentId(agentId);
        query.setTeamId(teamId);
        query.setFrom(parseTime(from));
        query.setTo(parseTime(to));
        query.setLimit(limit);
        query.setOffset(offset);
        applyAgentVisibility(query, agentId);
        return R.ok(boardService.list(query));
    }

    @Operation(summary = "看板统计")
    @GetMapping("/stats")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> stats(
            @RequestParam(required = false) String sources,
            @RequestParam(required = false) String statuses,
            @RequestParam(required = false) Long agentId,
            @RequestParam(required = false) Long teamId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {

        TaskBoardQuery query = new TaskBoardQuery();
        query.setWorkspaceId(currentWorkspaceId());
        query.setSourceTypes(split(sources));
        query.setStatuses(split(statuses));
        query.setAgentId(agentId);
        query.setTeamId(teamId);
        query.setFrom(parseTime(from));
        query.setTo(parseTime(to));
        applyAgentVisibility(query, agentId);
        // Stats ignore pagination so the counts match the full filter result.
        query.setLimit(null);
        query.setOffset(null);
        return R.ok(boardService.stats(query));
    }

    @Operation(summary = "单条投影详情")
    @GetMapping("/{sourceType}/{sourceId}")
    @RequireWorkspaceRole("viewer")
    public R<TaskBoardItemEntity> get(@PathVariable String sourceType,
                                      @PathVariable String sourceId) {
        TaskBoardItemEntity row = boardService.get(sourceType, sourceId);
        if (row != null && !agentScopeGuard.canSee(row.getAgentId())) {
            throw new aiworkerException(403, "无权访问该员工");
        }
        return R.ok(row);
    }

    /** 受限账号：指定员工必须可见；未指定时把可见员工集合下推到查询。 */
    private void applyAgentVisibility(TaskBoardQuery query, Long agentId) {
        Set<Long> visible = agentScopeGuard.visibleAgentIds();
        if (visible == null) {
            return;
        }
        if (agentId != null) {
            agentScopeGuard.require(agentId);
            return;
        }
        query.setAgentIds(new ArrayList<>(visible));
    }

    @Operation(summary = "手动触发一次投影对账")
    @PostMapping("/reconcile")
    @RequireWorkspaceRole("admin")
    public R<Map<String, Integer>> reconcile() {
        int rows = teamTaskSource.reconcile();
        return R.ok(Map.of("projected", rows));
    }

    private static String[] split(String csv) {
        if (csv == null || csv.isBlank()) {
            return null;
        }
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    private static LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private Long currentWorkspaceId() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            String header = attrs.getRequest().getHeader("X-Workspace-Id");
            if (header != null && !header.isBlank()) {
                try {
                    return Long.parseLong(header.trim());
                } catch (NumberFormatException ignored) {
                    // Unparseable header: fall through to the configured default workspace.
                }
            }
        }
        return WorkspaceDefaults.id();
    }
}
