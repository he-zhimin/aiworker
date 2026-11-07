package com.aiworker.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import com.aiworker.agent.binding.model.AgentSkillBinding;
import com.aiworker.agent.binding.model.AgentToolBinding;
import com.aiworker.agent.binding.repository.AgentSkillBindingMapper;
import com.aiworker.agent.binding.repository.AgentToolBindingMapper;
import com.aiworker.agent.vo.AgentWorkspaceVO;
import com.aiworker.memory.identity.MemoryScope;
import com.aiworker.workspace.document.model.WorkspaceFileEntity;
import com.aiworker.workspace.document.repository.WorkspaceFileMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 员工卡片统计：资料 / 技能 / 工具数量。
 *
 * <p>员工页使用跨工作区聚合接口 {@code GET /agents/all} 一次拉取全部员工，
 * 若前端逐卡片调用列表接口会产生 N+1 请求。这里用三条 GROUP BY 查询
 * 一次性补齐计数，随聚合结果返回。
 *
 * <ul>
 *   <li>资料：共享（TEAM / GLOBAL）工作区文件数，与上下文面板的「核心文件」一致；</li>
 *   <li>技能：显式启用的 {@code aiworker_agent_skill} 绑定数；</li>
 *   <li>工具：显式启用的 {@code aiworker_agent_tool} 绑定数。</li>
 * </ul>
 *
 * <p>员工显式关闭技能 / 工具时，卡片展示 0，避免出现「已禁用但仍有数字」的矛盾。
 *
 * @author aiworker Team
 */
@Service
@RequiredArgsConstructor
public class AgentRosterStatsService {

    private final WorkspaceFileMapper workspaceFileMapper;
    private final AgentSkillBindingMapper skillBindingMapper;
    private final AgentToolBindingMapper toolBindingMapper;

    /**
     * 为给定的员工列表就地填充计数字段。列表为空时直接返回。
     */
    public void attach(List<AgentWorkspaceVO> agents) {
        if (agents == null || agents.isEmpty()) {
            return;
        }
        List<Long> agentIds = agents.stream()
                .map(AgentWorkspaceVO::getId)
                .filter(java.util.Objects::nonNull)
                .toList();
        if (agentIds.isEmpty()) {
            return;
        }

        Map<Long, Integer> docCounts = countDocs(agentIds);
        Map<Long, Integer> skillCounts = countSkills(agentIds);
        Map<Long, Integer> toolCounts = countTools(agentIds);

        for (AgentWorkspaceVO agent : agents) {
            Long id = agent.getId();
            if (id == null) {
                continue;
            }
            agent.setContextFileCount(docCounts.getOrDefault(id, 0));
            agent.setSkillCount(Boolean.TRUE.equals(agent.getSkillsDisabled())
                    ? 0
                    : skillCounts.getOrDefault(id, 0));
            agent.setToolCount(Boolean.TRUE.equals(agent.getToolsDisabled())
                    ? 0
                    : toolCounts.getOrDefault(id, 0));
        }
    }

    private Map<Long, Integer> countDocs(List<Long> agentIds) {
        QueryWrapper<WorkspaceFileEntity> query = new QueryWrapper<WorkspaceFileEntity>()
                .select("agent_id", "COUNT(*) AS cnt")
                .in("agent_id", agentIds)
                .eq("deleted", 0)
                .and(w -> w.isNull("scope").or().in("scope", MemoryScope.TEAM, MemoryScope.GLOBAL))
                .groupBy("agent_id");
        return toCountMap(workspaceFileMapper.selectMaps(query));
    }

    private Map<Long, Integer> countSkills(List<Long> agentIds) {
        QueryWrapper<AgentSkillBinding> query = new QueryWrapper<AgentSkillBinding>()
                .select("agent_id", "COUNT(*) AS cnt")
                .in("agent_id", agentIds)
                .eq("deleted", 0)
                .eq("enabled", true)
                .groupBy("agent_id");
        return toCountMap(skillBindingMapper.selectMaps(query));
    }

    private Map<Long, Integer> countTools(List<Long> agentIds) {
        QueryWrapper<AgentToolBinding> query = new QueryWrapper<AgentToolBinding>()
                .select("agent_id", "COUNT(*) AS cnt")
                .in("agent_id", agentIds)
                .eq("deleted", 0)
                .eq("enabled", true)
                .groupBy("agent_id");
        return toCountMap(toolBindingMapper.selectMaps(query));
    }

    /**
     * 把 {@code SELECT agent_id, COUNT(*) AS cnt} 的结果转成 agentId → count。
     * 不同数据库对未加引号别名的返回大小写不一致，这里忽略大小写取值。
     */
    private Map<Long, Integer> toCountMap(List<Map<String, Object>> rows) {
        Map<Long, Integer> result = new HashMap<>();
        if (rows == null) {
            return result;
        }
        for (Map<String, Object> row : rows) {
            Object idValue = findIgnoreCase(row, "agent_id");
            Object countValue = findIgnoreCase(row, "cnt");
            if (idValue instanceof Number id && countValue instanceof Number count) {
                result.put(id.longValue(), count.intValue());
            }
        }
        return result;
    }

    private Object findIgnoreCase(Map<String, Object> row, String key) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}