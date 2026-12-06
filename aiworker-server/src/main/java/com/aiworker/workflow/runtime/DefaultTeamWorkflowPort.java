package com.aiworker.workflow.runtime;

import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.AgentTeamMemberEntity;
import com.aiworker.team.model.TeamTaskCreateCommand;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.model.TeamTaskStatus;
import com.aiworker.team.service.TeamDispatchService;
import com.aiworker.team.service.TeamService;
import com.aiworker.team.service.TeamTaskService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class DefaultTeamWorkflowPort implements TeamWorkflowPort {

    private final TeamService teams;
    private final TeamTaskService tasks;
    private final TeamDispatchService dispatch;
    private final ObjectMapper mapper;

    public DefaultTeamWorkflowPort(TeamService teams, TeamTaskService tasks,
                                   TeamDispatchService dispatch, ObjectMapper mapper) {
        this.teams = teams;
        this.tasks = tasks;
        this.dispatch = dispatch;
        this.mapper = mapper;
    }

    @Override
    public TeamNodeResult run(long teamId, long workspaceId, String prompt, String parentRunId,
                              int timeoutSecs, DagExecution execution) {
        AgentTeamEntity team = teams.getTeam(teamId, workspaceId);
        if (team == null || !TeamService.STATUS_ACTIVE.equals(team.getStatus())) {
            throw new IllegalArgumentException("team not found or not active: teamId=" + teamId
                    + ", workspaceId=" + workspaceId);
        }
        List<AgentTeamMemberEntity> members = teams.listMembers(teamId).stream()
                .filter(member -> !member.getAgentId().equals(team.getLeadAgentId()))
                .distinct().toList();
        if (members.isEmpty()) {
            throw new IllegalArgumentException("team has no executing members: teamId=" + teamId
                    + ", workspaceId=" + workspaceId);
        }
        if (timeoutSecs <= 0) {
            throw new IllegalArgumentException("team node timeout must be positive: " + timeoutSecs);
        }

        List<TeamTaskEntity> created = new ArrayList<>();
        try {
            for (AgentTeamMemberEntity member : members) {
                TeamTaskEntity task = tasks.createTask(TeamTaskCreateCommand.builder()
                        .teamId(teamId)
                        .subject("Workflow team node")
                        .description(prompt)
                        .assigneeAgentId(member.getAgentId())
                        .taskType("general")
                        .requireApproval(false)
                        .metadata(metadata(parentRunId, execution))
                        .build());
                created.add(task);
            }
            created.forEach(task -> dispatch.requestDispatch(teamId));
            return awaitTasks(teamId, created, timeoutSecs);
        } catch (RuntimeException e) {
            created.forEach(this::cancelQuietly);
            throw e;
        }
    }

    private TeamNodeResult awaitTasks(long teamId, List<TeamTaskEntity> created, int timeoutSecs) {
        Instant deadline = Instant.now().plusSeconds(timeoutSecs);
        Map<Long, TeamTaskEntity> latest = new LinkedHashMap<>();
        while (true) {
            boolean allTerminal = true;
            for (TeamTaskEntity task : created) {
                TeamTaskEntity current = tasks.getTask(task.getId());
                if (current == null || current.getTeamId() == null || current.getTeamId() != teamId) {
                    throw new IllegalStateException("team task disappeared or changed team: taskId=" + task.getId()
                            + ", teamId=" + teamId);
                }
                latest.put(task.getId(), current);
                allTerminal &= TeamTaskStatus.isTerminal(current.getStatus());
            }
            if (allTerminal) {
                return aggregate(latest);
            }
            if (!Instant.now().isBefore(deadline)) {
                List<Long> outstanding = latest.values().stream()
                        .filter(task -> !TeamTaskStatus.isTerminal(task.getStatus()))
                        .map(TeamTaskEntity::getId).toList();
                throw new IllegalStateException("team node timed out: teamId=" + teamId
                        + ", timeoutSecs=" + timeoutSecs + ", taskIds=" + outstanding);
            }
            try {
                TimeUnit.MILLISECONDS.sleep(Math.min(100, Math.max(1,
                        java.time.Duration.between(Instant.now(), deadline).toMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("team node wait interrupted: teamId=" + teamId, e);
            }
        }
    }

    private TeamNodeResult aggregate(Map<Long, TeamTaskEntity> tasks) {
        List<Long> failed = tasks.values().stream()
                .filter(task -> !TeamTaskStatus.COMPLETED.equals(task.getStatus()))
                .map(TeamTaskEntity::getId).toList();
        if (!failed.isEmpty()) {
            throw new IllegalStateException("team node tasks failed: taskIds=" + failed);
        }
        StringBuilder content = new StringBuilder();
        for (TeamTaskEntity task : tasks.values()) {
            if (!content.isEmpty()) {
                content.append("\n\n");
            }
            content.append("agent ").append(task.getAssigneeAgentId()).append(": ")
                    .append(task.getResult() == null ? "" : task.getResult());
        }
        return new TeamNodeResult(content.toString(), Map.of("taskCount", tasks.size()));
    }

    private String metadata(String parentRunId, DagExecution execution) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("parentRunId", parentRunId);
        metadata.put("workflowRunId", execution.lease().runId());
        metadata.put("nodeName", execution.nodeName());
        metadata.put("attemptNo", execution.attemptNo());
        metadata.put("reworkNo", execution.reworkNo());
        metadata.put("dispatchKey", execution.dispatchKey());
        try {
            return mapper.writeValueAsString(metadata);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize team node metadata", e);
        }
    }

    private void cancelQuietly(TeamTaskEntity task) {
        try {
            tasks.cancelTask(task.getId(), "workflow team node ended before completion");
            TeamTaskEntity latest = tasks.getTask(task.getId());
            dispatch.interruptRun(latest);
        } catch (RuntimeException ignored) {
            // A concurrently settled task is already terminal and cannot be cancelled.
        }
    }
}
