package com.aiworker.task.runtime;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.repository.AgentTeamMapper;
import com.aiworker.team.repository.TeamTaskMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link TaskRuntime} over a team board: {@code aiworker_team_task} translated into
 * the unified task graph. Prerequisite edges come from the task's
 * {@code blockedBy} JSON array (ids of prerequisite tasks).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeamTaskRuntime implements TaskRuntime {

    public static final String SOURCE_TYPE = "team";

    private final TeamTaskMapper teamTaskMapper;
    private final AgentTeamMapper teamMapper;

    @Override
    public String sourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public TaskGraphView load(Long teamId) {
        if (teamId == null) {
            throw new IllegalArgumentException("teamId is required");
        }
        AgentTeamEntity team = teamMapper.selectById(teamId);
        if (team == null) {
            throw new IllegalArgumentException("team not found: " + teamId);
        }
        List<TeamTaskEntity> tasks = teamTaskMapper.selectList(
                new LambdaQueryWrapper<TeamTaskEntity>()
                        .eq(TeamTaskEntity::getTeamId, teamId)
                        .orderByAsc(TeamTaskEntity::getTaskNumber));

        List<TaskNodeView> nodes = new ArrayList<>(tasks.size());
        int fallbackPosition = 0;
        for (TeamTaskEntity task : tasks) {
            fallbackPosition++;
            List<String> dependsOn = new ArrayList<>();
            for (Long blockerId : parseIdArray(task.getBlockedBy())) {
                dependsOn.add(String.valueOf(blockerId));
            }
            nodes.add(new TaskNodeView(
                    String.valueOf(task.getId()),
                    task.getTaskNumber() != null ? task.getTaskNumber() : fallbackPosition,
                    task.getSubject(),
                    task.getStatus(),
                    dependsOn,
                    task.getResult(),
                    task.getOwnerAgentId() != null ? task.getOwnerAgentId() : task.getAssigneeAgentId()));
        }
        return new TaskGraphView(SOURCE_TYPE, teamId, team.getName(), team.getStatus(), nodes);
    }

    private static List<Long> parseIdArray(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return JSONUtil.toList(json, Long.class);
        } catch (Exception e) {
            log.warn("[TeamTaskRuntime] failed to parse blockedBy '{}': {}", json, e.getMessage());
            return Collections.emptyList();
        }
    }
}