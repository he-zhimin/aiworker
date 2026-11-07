package com.aiworker.team.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.team.model.AgentTeamEntity;
import com.aiworker.team.model.AgentTeamMemberEntity;
import com.aiworker.team.model.TeamTaskEntity;
import com.aiworker.team.model.TeamTaskStatus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Renders the team context block ("TEAM.md") appended to an agent's system
 * prompt. The lead receives the full orchestration playbook; members receive
 * execution-focused instructions; agents outside any team receive a one-line
 * negative notice so the model never probes the team_tasks tool speculatively.
 *
 * The block is baked into the cached agent instance; {@code TeamChangedEvent}
 * evicts affected agents so composition changes surface on the next turn.
 *
 * @author aiworker Team
 */
@Component
@RequiredArgsConstructor
public class TeamContextBuilder {

    static final String NO_TEAM_NOTICE = """

            ## Team
            You are not part of any agent team. Do NOT call the team_tasks tool.
            """;

    /** Snapshot line cap; larger boards are folded behind a "…and N more" line. */
    static final int SNAPSHOT_MAX_LINES = 15;

    private final TeamService teamService;
    private final TeamTaskService taskService;
    private final AgentMapper agentMapper;

    /** Build the team context block for the given agent; never returns null. */
    public String buildTeamContext(Long agentId) {
        Optional<AgentTeamEntity> teamOpt = teamService.getTeamForAgent(agentId);
        if (teamOpt.isEmpty()) {
            return NO_TEAM_NOTICE;
        }
        AgentTeamEntity team = teamOpt.get();
        List<AgentTeamMemberEntity> members = teamService.listMembers(team.getId());
        boolean isLead = teamService.isLead(team, agentId);

        StringBuilder sb = new StringBuilder(2048);
        sb.append("\n\n## Team: ").append(team.getName()).append('\n');
        if (team.getDescription() != null && !team.getDescription().isBlank()) {
            sb.append(team.getDescription()).append('\n');
        }
        sb.append("Your role: ").append(isLead ? "LEAD — you orchestrate this team." : "MEMBER.")
                .append('\n');

        sb.append("""

                ### Members
                This is the complete and authoritative list of your team. Do NOT use tools to verify it.
                """);
        for (AgentTeamMemberEntity member : members) {
            AgentEntity agent = agentMapper.selectById(member.getAgentId());
            String name = agent != null && agent.getName() != null ? agent.getName()
                    : String.valueOf(member.getAgentId());
            sb.append("- **").append(name).append("** (agentId: ").append(member.getAgentId())
                    .append(", ").append(member.getRole()).append(')');
            if (member.getAgentId().equals(agentId)) {
                sb.append(" — you");
            } else if (agent != null && agent.getDescription() != null
                    && !agent.getDescription().isBlank()) {
                sb.append(": ").append(agent.getDescription().strip());
            }
            sb.append('\n');
        }

        sb.append(isLead ? leadPlaybook() : memberPlaybook());
        return sb.toString();
    }

    /**
     * Render a live snapshot of the team's non-terminal tasks for the lead's
     * per-turn runtime context, so the lead never duplicates in-flight work or
     * declares it finished. Returns null for non-leads, agents outside any
     * team, and boards with no active tasks — callers inject nothing in those
     * cases. Injected as a meta user message, never the system prompt, so the
     * per-turn variation cannot break the system prompt cache.
     */
    public String buildBoardSnapshot(Long agentId) {
        Optional<AgentTeamEntity> teamOpt = teamService.getTeamForAgent(agentId);
        if (teamOpt.isEmpty() || !teamService.isLead(teamOpt.get(), agentId)) {
            return null;
        }
        AgentTeamEntity team = teamOpt.get();
        List<TeamTaskEntity> all = taskService.listTasks(team.getId(), null);
        List<TeamTaskEntity> active = all.stream()
                .filter(t -> !TeamTaskStatus.isTerminal(t.getStatus()))
                .toList();
        if (active.isEmpty()) {
            return null;
        }
        Map<Long, Integer> numberById = new HashMap<>();
        for (TeamTaskEntity task : all) {
            numberById.put(task.getId(), task.getTaskNumber());
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("[team-board] Live board of team \"").append(team.getName())
                .append("\" — tasks currently in flight:\n");
        for (TeamTaskEntity task : active.subList(0, Math.min(active.size(), SNAPSHOT_MAX_LINES))) {
            sb.append("- #").append(task.getTaskNumber())
                    .append(" [").append(task.getStatus()).append("] ")
                    .append(task.getSubject())
                    .append(" (assignee: ").append(agentName(task.getAssigneeAgentId()));
            if (task.getProgressPercent() != null
                    && TeamTaskStatus.IN_PROGRESS.equals(task.getStatus())) {
                sb.append(", ").append(task.getProgressPercent()).append('%');
            }
            if (TeamTaskStatus.BLOCKED.equals(task.getStatus())) {
                List<Long> blockers = TeamTaskService.parseIdArray(task.getBlockedBy());
                if (!blockers.isEmpty()) {
                    sb.append(", waits on");
                    for (Long blockerId : blockers) {
                        Integer number = numberById.get(blockerId);
                        sb.append(" #").append(number != null ? number : blockerId);
                    }
                }
            }
            sb.append(")\n");
        }
        if (active.size() > SNAPSHOT_MAX_LINES) {
            sb.append("- …and ").append(active.size() - SNAPSHOT_MAX_LINES)
                    .append(" more (call team_tasks list for the full board)\n");
        }
        sb.append("Do NOT create a task duplicating any of the above, "
                + "and do NOT claim in-flight work is finished.");
        return sb.toString();
    }

    private String agentName(Long agentId) {
        if (agentId == null) {
            return "-";
        }
        AgentEntity agent = agentMapper.selectById(agentId);
        return agent != null && agent.getName() != null ? agent.getName()
                : String.valueOf(agentId);
    }

    /**
     * Coordinator (team lead) orchestration playbook, externalised to
     * {@code prompts/coordinator/lead-playbook.txt} so the delegation protocol
     * can be tuned without recompiling. Loaded lazily and cached by
     * {@link com.aiworker.agent.prompt.PromptLoader}.
     */
    private static String leadPlaybook() {
        return com.aiworker.agent.prompt.PromptLoader.loadPrompt("coordinator/lead-playbook");
    }

    /**
     * Team member execution playbook, externalised to
     * {@code prompts/coordinator/member-playbook.txt}.
     */
    private static String memberPlaybook() {
        return com.aiworker.agent.prompt.PromptLoader.loadPrompt("coordinator/member-playbook");
    }
}
