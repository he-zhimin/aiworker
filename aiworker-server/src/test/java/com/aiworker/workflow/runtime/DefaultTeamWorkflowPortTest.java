package com.aiworker.workflow.runtime;

import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.AgentTeamMemberEntity;
import com.aiworker.team.model.TeamTaskCreateCommand;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.service.TeamDispatchService;
import com.aiworker.team.service.TeamService;
import com.aiworker.team.service.TeamTaskService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DefaultTeamWorkflowPortTest {

    private final TeamService teams = mock(TeamService.class);
    private final TeamTaskService tasks = mock(TeamTaskService.class);
    private final TeamDispatchService dispatch = mock(TeamDispatchService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final DefaultTeamWorkflowPort port = new DefaultTeamWorkflowPort(teams, tasks, dispatch, mapper);

    @Test
    void runsEveryNonLeadMemberAndAggregatesCompletedResults() throws Exception {
        AgentTeamEntity team = activeTeam();
        when(teams.getTeam(7L, 99L)).thenReturn(team);
        when(teams.listMembers(7L)).thenReturn(List.of(member(1L, "lead"), member(4L, "member"), member(5L, "reviewer")));
        AtomicLong ids = new AtomicLong(100);
        when(tasks.createTask(any())).thenAnswer(invocation -> {
            TeamTaskCreateCommand command = invocation.getArgument(0);
            TeamTaskEntity task = new TeamTaskEntity();
            task.setId(ids.incrementAndGet());
            task.setTeamId(7L);
            task.setAssigneeAgentId(command.getAssigneeAgentId());
            task.setStatus("pending");
            return task;
        });
        when(tasks.getTask(anyLong())).thenAnswer(invocation -> {
            long id = invocation.getArgument(0);
            TeamTaskEntity task = new TeamTaskEntity();
            task.setId(id);
            task.setTeamId(7L);
            task.setAssigneeAgentId(id == 101L ? 4L : 5L);
            task.setStatus("completed");
            task.setResult("done-" + id);
            return task;
        });
        DagExecution execution = new DagExecution(new WorkflowLease(1L, 99L, "owner", 2,
                Instant.parse("2026-12-02T00:00:30Z")), 2, 1, "dispatch", "team-node");

        TeamNodeResult result = port.run(7L, 99L, "build", "1", 30, execution);

        assertTrue(result.content().contains("agent 4"));
        assertTrue(result.content().contains("agent 5"));
        assertEquals(2, result.metadata().get("taskCount"));
        ArgumentCaptor<TeamTaskCreateCommand> captor = ArgumentCaptor.forClass(TeamTaskCreateCommand.class);
        verify(tasks, times(2)).createTask(captor.capture());
        assertTrue(captor.getAllValues().stream().noneMatch(command -> command.getAssigneeAgentId().equals(1L)));
        assertTrue(captor.getAllValues().stream().allMatch(command -> !Boolean.TRUE.equals(command.getRequireApproval())));
        String metadata = captor.getValue().getMetadata();
        assertEquals("1", mapper.readTree(metadata).get("workflowRunId").asText());
        assertEquals("team-node", mapper.readTree(metadata).get("nodeName").asText());
        assertEquals("dispatch", mapper.readTree(metadata).get("dispatchKey").asText());
        verify(dispatch, times(2)).requestDispatch(7L);
    }

    @Test
    void crossWorkspaceTeamIsRejectedBeforeCreatingTasks() {
        when(teams.getTeam(7L, 100L)).thenReturn(null);
        DagExecution execution = new DagExecution(new WorkflowLease(1L, 100L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "dispatch", "team-node");
        assertThrows(IllegalArgumentException.class, () -> port.run(7L, 100L, "build", "1", 30, execution));
        verifyNoInteractions(tasks, dispatch);
    }

    @Test
    void timeoutCancelsOutstandingTasksAndInterruptsTheirRuns() {
        AgentTeamEntity team = activeTeam();
        when(teams.getTeam(7L, 99L)).thenReturn(team);
        when(teams.listMembers(7L)).thenReturn(List.of(member(4L, "member")));
        when(tasks.createTask(any())).thenAnswer(invocation -> {
            TeamTaskEntity task = new TeamTaskEntity();
            task.setId(100L);
            task.setTeamId(7L);
            task.setStatus("pending");
            return task;
        });
        when(tasks.getTask(100L)).thenAnswer(invocation -> {
            TeamTaskEntity task = new TeamTaskEntity();
            task.setId(100L);
            task.setTeamId(7L);
            task.setStatus("in_progress");
            task.setConversationId("conversation-100");
            return task;
        });
        DagExecution execution = new DagExecution(new WorkflowLease(1L, 99L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "dispatch", "team-node");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> port.run(7L, 99L, "build", "1", 1, execution));
        assertTrue(error.getMessage().contains("100"));
        verify(tasks).cancelTask(eq(100L), contains("workflow team node"));
        verify(dispatch).interruptRun(argThat(task -> "conversation-100".equals(task.getConversationId())));
    }

    private AgentTeamEntity activeTeam() {
        AgentTeamEntity team = new AgentTeamEntity();
        team.setId(7L);
        team.setWorkspaceId(99L);
        team.setLeadAgentId(1L);
        team.setStatus("active");
        return team;
    }

    private AgentTeamMemberEntity member(long agentId, String role) {
        AgentTeamMemberEntity member = new AgentTeamMemberEntity();
        member.setTeamId(7L);
        member.setAgentId(agentId);
        member.setRole(role);
        return member;
    }
}
