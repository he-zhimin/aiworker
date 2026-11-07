package com.aiworker.taskboard.source;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.taskboard.model.TaskBoardSource;
import com.aiworker.taskboard.model.TaskBoardStatus;
import com.aiworker.taskboard.service.TaskBoardProjection;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.model.TeamTaskStatus;
import com.aiworker.team.repository.AgentTeamMapper;
import com.aiworker.team.repository.TeamTaskMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Projects {@code aiworker_team_task} onto the unified board.
 *
 * <p>Team tasks already have a rich lifecycle (dependency blocking, dispatch
 * leases, an {@code in_review} approval gate, failure counters). This adapter
 * maps that lifecycle onto the board's unified state machine while keeping the
 * native status in {@code metadata.originalStatus} so the detail drawer can
 * still show (and link back to) the source record.
 *
 * @author aiworker Team
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TeamTaskSourceAdapter {

    private final TeamTaskMapper teamTaskMapper;
    private final AgentTeamMapper teamMapper;
    private final TaskBoardProjection projection;

    /**
     * Full sweep: rebuilds every team-task projection.
     *
     * @return number of rows projected
     */
    public int reconcile() {
        Map<Long, Long> workspaceByTeam = new HashMap<>();
        for (AgentTeamEntity team : teamMapper.selectList(null)) {
            if (team.getId() != null && team.getWorkspaceId() != null) {
                workspaceByTeam.put(team.getId(), team.getWorkspaceId());
            }
        }

        List<TeamTaskEntity> tasks = teamTaskMapper.selectList(new LambdaQueryWrapper<>());
        int projected = 0;
        for (TeamTaskEntity task : tasks) {
            Long workspaceId = workspaceByTeam.get(task.getTeamId());
            if (workspaceId == null || task.getId() == null) {
                continue;
            }
            String unified = mapStatus(task.getStatus());
            projection.upsert(TaskBoardSource.TEAM_TASK, String.valueOf(task.getId()), row -> {
                row.setWorkspaceId(workspaceId);
                row.setTeamId(task.getTeamId());
                row.setTitle(task.getSubject());
                row.setStatus(unified);
                row.setAgentId(task.getOwnerAgentId() != null
                        ? task.getOwnerAgentId()
                        : task.getAssigneeAgentId());
                row.setRequester(task.getUsername());
                row.setChannel(task.getChannel());
                row.setStartedAt(task.getCreateTime());
                row.setFinishedAt(isTerminal(task.getStatus()) ? task.getUpdateTime() : null);
                row.setSortTime(task.getUpdateTime() != null ? task.getUpdateTime() : task.getCreateTime());
                row.setWaitingReason(TaskBoardStatus.WAITING_HUMAN.equals(unified) ? "approval" : null);
                row.setMetadata(metadata(task));
            });
            projected++;
        }
        log.debug("[task-board] team_task sweep projected {} rows", projected);
        return projected;
    }

    /** Single-task projection, used for write-through once TeamTaskService is wired. */
    public void syncOne(TeamTaskEntity task, Long workspaceId) {
        if (task == null || task.getId() == null || workspaceId == null) {
            return;
        }
        String unified = mapStatus(task.getStatus());
        projection.upsert(TaskBoardSource.TEAM_TASK, String.valueOf(task.getId()), row -> {
            row.setWorkspaceId(workspaceId);
            row.setTeamId(task.getTeamId());
            row.setTitle(task.getSubject());
            row.setStatus(unified);
            row.setAgentId(task.getOwnerAgentId() != null ? task.getOwnerAgentId() : task.getAssigneeAgentId());
            row.setRequester(task.getUsername());
            row.setChannel(task.getChannel());
            row.setStartedAt(task.getCreateTime());
            row.setFinishedAt(isTerminal(task.getStatus()) ? task.getUpdateTime() : null);
            row.setWaitingReason(TaskBoardStatus.WAITING_HUMAN.equals(unified) ? "approval" : null);
            row.setMetadata(metadata(task));
        });
    }

    static String mapStatus(String nativeStatus) {
        if (nativeStatus == null) {
            return TaskBoardStatus.QUEUED;
        }
        return switch (nativeStatus) {
            case TeamTaskStatus.PENDING, TeamTaskStatus.BLOCKED, TeamTaskStatus.STALE ->
                    TaskBoardStatus.QUEUED;
            case TeamTaskStatus.IN_PROGRESS -> TaskBoardStatus.RUNNING;
            case TeamTaskStatus.IN_REVIEW -> TaskBoardStatus.WAITING_HUMAN;
            case TeamTaskStatus.COMPLETED -> TaskBoardStatus.COMPLETED;
            case TeamTaskStatus.FAILED -> TaskBoardStatus.FAILED;
            case TeamTaskStatus.CANCELLED -> TaskBoardStatus.CANCELLED;
            default -> TaskBoardStatus.QUEUED;
        };
    }

    static boolean isTerminal(String nativeStatus) {
        return TeamTaskStatus.COMPLETED.equals(nativeStatus)
                || TeamTaskStatus.FAILED.equals(nativeStatus)
                || TeamTaskStatus.CANCELLED.equals(nativeStatus);
    }

    private static String metadata(TeamTaskEntity task) {
        // Hand-rolled on purpose: values are enums / numbers we control, so a
        // full ObjectMapper round-trip would only add failure modes.
        return "{\"originalStatus\":\"" + task.getStatus() + "\""
                + ",\"taskNumber\":" + (task.getTaskNumber() == null ? 0 : task.getTaskNumber())
                + ",\"requireApproval\":" + Boolean.TRUE.equals(task.getRequireApproval())
                + ",\"progressPercent\":" + (task.getProgressPercent() == null ? 0 : task.getProgressPercent())
                + "}";
    }
}
