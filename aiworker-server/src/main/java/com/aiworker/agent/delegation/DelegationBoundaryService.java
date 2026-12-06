package com.aiworker.agent.delegation;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.team.model.AgentTeamMemberEntity;
import com.aiworker.team.repository.AgentTeamMemberMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 委派边界判定。
 *
 * <p>把"谁可以委派给谁"从"任何已启用员工"收敛为关系驱动：
 * <ul>
 *   <li>同一团队的成员之间——自动放行，团队协作体验不变；</li>
 *   <li>显式白名单（{@code aiworker.delegation.cross-team-allowlist}，
 *       形如 {@code 源员工->目标员工}）——放行；</li>
 *   <li>跨团队——默认拦截；将 {@code aiworker.delegation.cross-team-policy}
 *       设为 {@code allow} 可恢复旧的全员互调行为。</li>
 * </ul>
 *
 * <p>两条硬规则不受策略开关影响：员工不能委派给自己；不能跨工作区委派。
 * 调用方身份缺失（非模型发起的内部调用，拿不到 ChatOrigin.agentId）时放行，
 * 因为模型发起的工具调用一定带身份，而内部调用由代码路径控制。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DelegationBoundaryService {

    public enum Outcome {
        /** 调用方与目标属于同一团队。 */
        SAME_TEAM,
        /** 命中跨团队白名单。 */
        WHITELISTED,
        /** 跨团队但全局策略为 allow。 */
        CROSS_TEAM_ALLOWED,
        /** 调用方身份不可用（放行，见类注释）。 */
        UNVERIFIED_CALLER,
        /** 员工试图委派给自己。 */
        SELF_DENIED,
        /** 目标员工属于其他工作区。 */
        WORKSPACE_DENIED,
        /** 跨团队且未授权。 */
        CROSS_TEAM_DENIED
    }

    public record Decision(boolean allowed, Outcome outcome, String reason) {
        public static Decision allow(Outcome outcome, String reason) {
            return new Decision(true, outcome, reason);
        }

        public static Decision deny(Outcome outcome, String reason) {
            return new Decision(false, outcome, reason);
        }
    }

    private final AgentTeamMemberMapper memberMapper;

    @Value("${aiworker.delegation.cross-team-policy:deny}")
    private String crossTeamPolicy;

    /**
     * 跨团队白名单，每项形如 {@code 源员工名->目标员工名}。
     * 逗号分隔配置（环境变量 AIWORKER_DELEGATION_CROSS_TEAM_ALLOWLIST）。
     */
    @Value("${aiworker.delegation.cross-team-allowlist:}")
    private List<String> crossTeamAllowlist;

    /** 单次判定（委派入口使用）。{@code caller} 为 null 表示身份不可用。 */
    public Decision evaluate(AgentEntity caller, AgentEntity target) {
        if (caller == null) {
            return Decision.allow(Outcome.UNVERIFIED_CALLER, "调用方身份不可用");
        }
        Map<Long, Long> teams = teamsOf(List.of(caller.getId(), target.getId()));
        return decide(caller, target, teams);
    }

    /** 批量过滤（listAvailableAgents 使用）：只返回当前调用方可见的目标。 */
    public List<AgentEntity> filterVisible(AgentEntity caller, List<AgentEntity> candidates) {
        if (caller == null) {
            return candidates;
        }
        List<Long> ids = new ArrayList<>(candidates.size() + 1);
        ids.add(caller.getId());
        for (AgentEntity candidate : candidates) {
            if (candidate.getId() != null) {
                ids.add(candidate.getId());
            }
        }
        Map<Long, Long> teams = teamsOf(ids);
        List<AgentEntity> visible = new ArrayList<>(candidates.size());
        for (AgentEntity candidate : candidates) {
            if (decide(caller, candidate, teams).allowed()) {
                visible.add(candidate);
            }
        }
        return visible;
    }

    private Decision decide(AgentEntity caller, AgentEntity target, Map<Long, Long> teams) {
        if (Objects.equals(caller.getId(), target.getId())) {
            return Decision.deny(Outcome.SELF_DENIED, "禁止员工委派给自己");
        }
        if (caller.getWorkspaceId() != null && target.getWorkspaceId() != null
                && !caller.getWorkspaceId().equals(target.getWorkspaceId())) {
            return Decision.deny(Outcome.WORKSPACE_DENIED, "目标员工属于其他工作区");
        }
        Long callerTeam = teams.get(caller.getId());
        Long targetTeam = teams.get(target.getId());
        if (callerTeam != null && callerTeam.equals(targetTeam)) {
            return Decision.allow(Outcome.SAME_TEAM, "同一团队成员");
        }
        if (isAllowlisted(caller.getName(), target.getName())) {
            return Decision.allow(Outcome.WHITELISTED, "命中跨团队白名单");
        }
        if ("allow".equalsIgnoreCase(crossTeamPolicy == null ? "" : crossTeamPolicy.trim())) {
            return Decision.allow(Outcome.CROSS_TEAM_ALLOWED, "跨团队策略为 allow");
        }
        return Decision.deny(Outcome.CROSS_TEAM_DENIED, "跨团队委派未授权");
    }

    /** 一次查询取出所有相关员工的团队归属（同一员工最多属于一个团队）。 */
    private Map<Long, Long> teamsOf(List<Long> agentIds) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (Long id : agentIds) {
            if (id != null) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> teamByAgent = new HashMap<>();
        try {
            List<AgentTeamMemberEntity> members = memberMapper.selectList(
                    new LambdaQueryWrapper<AgentTeamMemberEntity>()
                            .in(AgentTeamMemberEntity::getAgentId, ids));
            for (AgentTeamMemberEntity member : members) {
                if (member.getAgentId() != null && member.getTeamId() != null) {
                    teamByAgent.putIfAbsent(member.getAgentId(), member.getTeamId());
                }
            }
        } catch (Exception e) {
            // 团队表不可用时按"无团队"处理：策略仍生效（跨团队需授权），
            // 不会因为查库失败而放开边界。
            log.warn("Failed to resolve team membership for delegation boundary: {}", e.getMessage());
        }
        return teamByAgent;
    }

    private boolean isAllowlisted(String callerName, String targetName) {
        if (crossTeamAllowlist == null || crossTeamAllowlist.isEmpty()
                || callerName == null || targetName == null) {
            return false;
        }
        for (String entry : crossTeamAllowlist) {
            if (entry == null) {
                continue;
            }
            int sep = entry.indexOf("->");
            if (sep < 0) {
                continue;
            }
            String from = entry.substring(0, sep).trim();
            String to = entry.substring(sep + 2).trim();
            if (from.equalsIgnoreCase(callerName.trim()) && to.equalsIgnoreCase(targetName.trim())) {
                return true;
            }
        }
        return false;
    }
}