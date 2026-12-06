package com.aiworker.sop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.aiworker.sop.dto.SopEdge;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopNode;
import com.aiworker.sop.model.ConversationSopStateEntity;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.repository.ConversationSopStateMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Persists and renders per-conversation SOP progress.
 *
 * <p>Runtime state lives in {@code aiworker_conversation_sop_state}. The agent
 * loop does not own a SOP node; it reads this row each turn to inject the
 * current-node prompt and to enforce the node tool allowlist.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SopStateService {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_WAITING_HUMAN = "waiting_human";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_CANCELLED = "cancelled";

    private static final String STACK_KEY = "_sopStack";
    private static final int MAX_SUBFLOW_DEPTH = 3;

    private final ConversationSopStateMapper stateMapper;
    private final SopService sopService;
    private final ObjectMapper objectMapper;

    /** Optional per-agent branch resolver; absent in minimal unit-test setups. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SopBranchService sopBranchService;

    /** Everything the prompt renderer and tool guard need for one turn. */
    public record RuntimeContext(
            SopEntity sop,
            SopGraph graph,
            SopNode node,
            ConversationSopStateEntity state,
            Map<String, Object> slots
    ) {
    }

    public record AdvanceResult(boolean ok, String message, String nodeId, String status) {
    }

    public Optional<RuntimeContext> load(String conversationId) {
        ConversationSopStateEntity state = activeState(conversationId);
        if (state == null) {
            return Optional.empty();
        }
        SopEntity sop = state.getBranchId() != null && sopBranchService != null
                ? sopBranchService.projectForState(state.getSopId(), state.getBranchId())
                : sopService.get(state.getSopId());
        if (sop == null) {
            return Optional.empty();
        }
        SopGraph graph = sopService.parseGraph(sop);
        SopNode node = findNode(graph, state.getNodeId());
        if (node == null) {
            // The graph was edited and the active node disappeared. Cancel the
            // stale run so the conversation is not permanently stuck in a
            // node that no longer exists.
            state.setStatus(STATUS_CANCELLED);
            stateMapper.updateById(state);
            log.warn("[SOP] Cancelled stale state conversation={} sop={} missing node={}",
                    conversationId, state.getSopId(), state.getNodeId());
            return Optional.empty();
        }
        return Optional.of(new RuntimeContext(sop, graph, node, state, parseSlots(state.getSlotsJson())));
    }

    @Transactional
    public void activate(String conversationId, Long workspaceId, SopEntity sop) {
        activate(conversationId, workspaceId, sop, null);
    }

    @Transactional
    public void activate(String conversationId, Long workspaceId, SopEntity sop, Long branchId) {
        if (conversationId == null || conversationId.isBlank() || sop == null) {
            return;
        }
        SopGraph graph = sopService.parseGraph(sop);
        String start = graph.getStartNodeId();
        if (start == null || start.isBlank()) {
            throw new IllegalArgumentException("SOP has no startNodeId");
        }
        ConversationSopStateEntity state = latestState(conversationId);
        boolean fresh = state == null;
        if (fresh) {
            state = new ConversationSopStateEntity();
            state.setConversationId(conversationId);
        }
        state.setStartedAt(LocalDateTime.now());
        state.setWorkspaceId(workspaceId == null ? sop.getWorkspaceId() : workspaceId);
        state.setSopId(sop.getId());
        state.setBranchId(branchId);
        state.setNodeId(start);
        state.setStatus(STATUS_ACTIVE);
        state.setSlotsJson("{}");
        if (fresh) {
            stateMapper.insert(state);
        } else {
            stateMapper.updateById(state);
        }
        log.info("[SOP] Activated sop={} conversation={} node={}", sop.getId(), conversationId, start);
    }

    /**
     * Advance to a directly reachable node, merging collected slots.
     */
    @Transactional
    public AdvanceResult advance(String conversationId, String nextNodeId, Map<String, Object> slotUpdates) {
        RuntimeContext ctx = load(conversationId)
                .orElseThrow(() -> new IllegalStateException("当前会话没有活动 SOP"));
        if (!STATUS_ACTIVE.equals(ctx.state().getStatus())) {
            return new AdvanceResult(false,
                    "当前 SOP 状态为 " + ctx.state().getStatus() + "，不能推进", ctx.state().getNodeId(),
                    ctx.state().getStatus());
        }
        SopGraph graph = ctx.graph();
        SopNode target = findNode(graph, nextNodeId);
        if (target == null) {
            return new AdvanceResult(false, "目标节点不存在: " + nextNodeId,
                    ctx.state().getNodeId(), ctx.state().getStatus());
        }
        if (!isReachable(ctx.state().getNodeId(), nextNodeId, graph)) {
            return new AdvanceResult(false,
                    "只能推进到当前节点的直接后继: " + ctx.state().getNodeId() + " -> " + nextNodeId,
                    ctx.state().getNodeId(), ctx.state().getStatus());
        }

        Map<String, Object> slots = new LinkedHashMap<>(ctx.slots());
        if (slotUpdates != null) {
            for (Map.Entry<String, Object> entry : slotUpdates.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    continue;
                }
                if (entry.getValue() == null) {
                    slots.remove(entry.getKey());
                } else {
                    slots.put(entry.getKey(), entry.getValue());
                }
            }
        }

        ConversationSopStateEntity state = ctx.state();
        state.setSlotsJson(writeJson(slots));

        // subflow: push the parent frame and enter the child SOP.
        if ("subflow".equalsIgnoreCase(target.getType())) {
            SopEntity child = resolveChildSop(target.getSubSopId());
            if (child != null) {
                List<Map<String, Object>> stack = stack(slots);
                if (stack.size() >= MAX_SUBFLOW_DEPTH) {
                    return new AdvanceResult(false, "子流程嵌套超过 " + MAX_SUBFLOW_DEPTH + " 层",
                            state.getNodeId(), state.getStatus());
                }
                Map<String, Object> frame = new LinkedHashMap<>();
                frame.put("sopId", state.getSopId());
                frame.put("nodeId", state.getNodeId());
                frame.put("slots", new LinkedHashMap<>(slots));
                stack.add(frame);
                slots.put(STACK_KEY, stack);
                SopGraph childGraph = sopService.parseGraph(child);
                state.setSopId(child.getId());
                state.setNodeId(childGraph.getStartNodeId());
                state.setSlotsJson(writeJson(slots));
                stateMapper.updateById(state);
                return new AdvanceResult(true, "已进入子流程 " + child.getName(),
                        state.getNodeId(), state.getStatus());
            }
        }

        state.setNodeId(nextNodeId);
        boolean terminal = graph.getTerminalNodeIds() != null
                && graph.getTerminalNodeIds().contains(nextNodeId);
        if ("handoff".equalsIgnoreCase(target.getType())) {
            // StaffDeck-style handoff nodes end the automated flow and wait for
            // a human; they are not "active" nodes the agent should keep driving.
            state.setStatus(STATUS_WAITING_HUMAN);
        } else if (terminal || "terminal".equalsIgnoreCase(target.getType())) {
            if (!popSubflow(state, slots)) {
                state.setStatus(STATUS_COMPLETED);
            }
        }
        stateMapper.updateById(state);
        return new AdvanceResult(true, "已推进到 " + nextNodeId, state.getNodeId(), state.getStatus());
    }

    @Transactional
    public void handoff(String conversationId) {
        ConversationSopStateEntity state = activeState(conversationId);
        if (state == null) {
            return;
        }
        state.setStatus(STATUS_WAITING_HUMAN);
        stateMapper.updateById(state);
    }

    @Transactional
    public void resume(String conversationId) {
        ConversationSopStateEntity state = activeState(conversationId);
        if (state == null) {
            return;
        }
        state.setStatus(STATUS_ACTIVE);
        stateMapper.updateById(state);
    }

    @Transactional
    public void cancel(String conversationId) {
        ConversationSopStateEntity state = activeState(conversationId);
        if (state == null) {
            return;
        }
        state.setStatus(STATUS_CANCELLED);
        stateMapper.updateById(state);
    }

    /** Null means "no per-node restriction"; empty set means "allow nothing extra". */
    public Set<String> allowedToolNames(String conversationId) {
        RuntimeContext ctx = load(conversationId).orElse(null);
        if (ctx == null || ctx.node() == null) {
            return null;
        }
        Set<String> allowed = new LinkedHashSet<>();
        if (ctx.node().getAllowedTools() != null) {
            for (String tool : ctx.node().getAllowedTools()) {
                if (tool != null && !tool.isBlank()) {
                    allowed.add(tool.trim());
                }
            }
        }
        if (ctx.node().getCapabilityRefs() != null
                && ctx.node().getCapabilityRefs().getToolIds() != null) {
            for (String tool : ctx.node().getCapabilityRefs().getToolIds()) {
                if (tool != null && !tool.isBlank()) {
                    allowed.add(tool.trim());
                }
            }
        }
        if (ctx.node().getAllowedActions() != null) {
            for (String action : ctx.node().getAllowedActions()) {
                if (action == null) {
                    continue;
                }
                String trimmed = action.trim();
                if (trimmed.startsWith("call_tool:")) {
                    String name = trimmed.substring("call_tool:".length()).trim();
                    if (!name.isEmpty()) {
                        allowed.add(name);
                    }
                }
            }
        }
        return allowed;
    }

    /** Human-readable prompt block; empty when the conversation has no SOP. */
    public String renderContext(String conversationId) {
        RuntimeContext ctx = load(conversationId).orElse(null);
        if (ctx == null || ctx.node() == null) {
            return "";
        }
        SopNode node = ctx.node();
        SopGraph graph = ctx.graph();
        StringBuilder sb = new StringBuilder("<active-sop>\n");
        sb.append("名称: ").append(ctx.sop().getName()).append('\n');
        sb.append("版本: ").append(ctx.sop().getVersion());
        if (ctx.state().getBranchId() != null) {
            sb.append("（员工级分支）");
        }
        sb.append('\n');
        sb.append("状态: ").append(ctx.state().getStatus()).append('\n');
        if (graph.getGoal() != null && !graph.getGoal().isEmpty()) {
            sb.append("流程目标: ").append(String.join("；", graph.getGoal())).append('\n');
        }
        if (graph.getRequiredInfo() != null && !graph.getRequiredInfo().isEmpty()) {
            sb.append("全局必填信息: ").append(String.join("、", graph.getRequiredInfo())).append('\n');
        }
        if (graph.getResponseRules() != null && !graph.getResponseRules().isEmpty()) {
            sb.append("回复规则: ").append(String.join("；", graph.getResponseRules())).append('\n');
        }
        sb.append("当前节点: [").append(node.getNodeId()).append("] ")
                .append(node.getName()).append(" (").append(node.getType()).append(")\n");
        if (node.getInstruction() != null && !node.getInstruction().isBlank()) {
            sb.append("节点指令: ").append(node.getInstruction()).append('\n');
        }
        if (node.getExpectedInfo() != null && !node.getExpectedInfo().isEmpty()) {
            sb.append("需要收集: ").append(String.join("、", node.getExpectedInfo())).append('\n');
        }
        if (!ctx.slots().isEmpty()) {
            sb.append("已收集: ").append(renderSlots(ctx.slots())).append('\n');
        }
        if (node.getAllowedActions() != null && !node.getAllowedActions().isEmpty()) {
            sb.append("允许动作: ").append(String.join("、", node.getAllowedActions())).append('\n');
        }
        if (node.getAllowedTools() != null && !node.getAllowedTools().isEmpty()) {
            sb.append("允许工具: ").append(String.join("、", node.getAllowedTools())).append('\n');
        }
        if (node.getKnowledgeScope() != null && !node.getKnowledgeScope().isEmpty()) {
            sb.append("知识范围: ").append(renderScope(node.getKnowledgeScope())).append('\n');
        }
        if (node.getCapabilityRefs() != null) {
            var refs = node.getCapabilityRefs();
            if (refs.getToolIds() != null && !refs.getToolIds().isEmpty()) {
                sb.append("能力-工具: ").append(String.join("、", refs.getToolIds())).append('\n');
            }
            if (refs.getKnowledgeBaseIds() != null && !refs.getKnowledgeBaseIds().isEmpty()) {
                sb.append("能力-知识库: ").append(String.join("、", refs.getKnowledgeBaseIds())).append('\n');
            }
            if (refs.getGeneralSkillIds() != null && !refs.getGeneralSkillIds().isEmpty()) {
                sb.append("能力-通用技能: ").append(String.join("、", refs.getGeneralSkillIds())).append('\n');
            }
        }
        if (node.getRetryPolicy() != null && !node.getRetryPolicy().isEmpty()) {
            sb.append("重试策略: ").append(renderScope(node.getRetryPolicy())).append('\n');
        }
        if (node.getAssigneeNotifyChannel() != null && !node.getAssigneeNotifyChannel().isBlank()) {
            sb.append("人工处理通知渠道: ").append(node.getAssigneeNotifyChannel()).append('\n');
        }
        List<SopNode> next = successors(graph, node.getNodeId());
        if (!next.isEmpty()) {
            sb.append("可达下一节点:\n");
            for (SopNode candidate : next) {
                sb.append("- [").append(candidate.getNodeId()).append("] ")
                        .append(candidate.getName());
                SopEdge edge = edgeBetween(graph, node.getNodeId(), candidate.getNodeId());
                if (edge != null && edge.getCondition() != null && !edge.getCondition().isBlank()) {
                    sb.append(" — ").append(edge.getCondition());
                }
                sb.append('\n');
            }
        }
        sb.append("推进方式: 完成当前节点后调用 sop_advance(nextNodeId, slotsJson)。")
                .append("不要臆造不在列表中的节点；需要人工处理时调用 sop_handoff。\n");
        sb.append("</active-sop>");
        return sb.length() > 6000 ? sb.substring(0, 6000) + "\n</active-sop>" : sb.toString();
    }

    public SopNode current(String conversationId) {
        return load(conversationId).map(RuntimeContext::node).orElse(null);
    }

    public Map<String, Object> slots(String conversationId) {
        return load(conversationId).map(RuntimeContext::slots).orElse(Map.of());
    }

    /**
     * The most recent state row for a conversation regardless of status.
     * Activation reuses it so the unique {@code (conversation_id, deleted)}
     * key is never violated after a previous SOP completed.
     */
    public ConversationSopStateEntity latestState(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        return stateMapper.selectOne(new LambdaQueryWrapper<ConversationSopStateEntity>()
                .eq(ConversationSopStateEntity::getConversationId, conversationId)
                .orderByDesc(ConversationSopStateEntity::getUpdateTime)
                .last("LIMIT 1"));
    }

    public ConversationSopStateEntity activeState(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        return stateMapper.selectOne(new LambdaQueryWrapper<ConversationSopStateEntity>()
                .eq(ConversationSopStateEntity::getConversationId, conversationId)
                .in(ConversationSopStateEntity::getStatus,
                        List.of(STATUS_ACTIVE, STATUS_WAITING_HUMAN))
                .orderByDesc(ConversationSopStateEntity::getUpdateTime)
                .last("LIMIT 1"));
    }

    private boolean popSubflow(ConversationSopStateEntity state, Map<String, Object> slots) {
        List<Map<String, Object>> stack = stack(slots);
        if (stack.isEmpty()) {
            return false;
        }
        Map<String, Object> frame = stack.remove(stack.size() - 1);
        Object sopId = frame.get("sopId");
        Object nodeId = frame.get("nodeId");
        if (sopId instanceof Number number) {
            state.setSopId(number.longValue());
        }
        if (nodeId != null) {
            state.setNodeId(String.valueOf(nodeId));
        }
        Object parentSlots = frame.get("slots");
        if (parentSlots instanceof Map<?, ?> map) {
            Map<String, Object> restored = new LinkedHashMap<>();
            map.forEach((k, v) -> restored.put(String.valueOf(k), v));
            restored.put(STACK_KEY, stack);
            state.setSlotsJson(writeJson(restored));
        } else {
            state.setSlotsJson(writeJson(slots));
        }
        state.setStatus(STATUS_ACTIVE);
        return true;
    }

    private SopEntity resolveChildSop(String subSopId) {
        if (subSopId == null || subSopId.isBlank()) {
            return null;
        }
        try {
            return sopService.get(Long.parseLong(subSopId.trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean isReachable(String from, String to, SopGraph graph) {
        if (graph.getEdges() == null) {
            return false;
        }
        for (SopEdge edge : graph.getEdges()) {
            if (from.equals(edge.getFrom()) && to.equals(edge.getTo())) {
                return true;
            }
        }
        return false;
    }

    private List<SopNode> successors(SopGraph graph, String nodeId) {
        List<SopNode> result = new ArrayList<>();
        if (graph.getEdges() == null) {
            return result;
        }
        Set<String> ids = new LinkedHashSet<>();
        for (SopEdge edge : graph.getEdges()) {
            if (nodeId.equals(edge.getFrom())) {
                ids.add(edge.getTo());
            }
        }
        for (String id : ids) {
            SopNode node = findNode(graph, id);
            if (node != null) {
                result.add(node);
            }
        }
        return result;
    }

    private SopEdge edgeBetween(SopGraph graph, String from, String to) {
        if (graph.getEdges() == null) {
            return null;
        }
        for (SopEdge edge : graph.getEdges()) {
            if (from.equals(edge.getFrom()) && to.equals(edge.getTo())) {
                return edge;
            }
        }
        return null;
    }

    public SopNode findNode(SopGraph graph, String nodeId) {
        if (graph == null || nodeId == null || graph.getNodes() == null) {
            return null;
        }
        for (SopNode node : graph.getNodes()) {
            if (node != null && nodeId.equals(node.getNodeId())) {
                return node;
            }
        }
        return null;
    }

    private String renderScope(Map<String, Object> scope) {
        try {
            return objectMapper.writeValueAsString(scope);
        } catch (Exception e) {
            return scope.toString();
        }
    }

    private String renderSlots(Map<String, Object> slots) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> entry : slots.entrySet()) {
            if (STACK_KEY.equals(entry.getKey())) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> stack(Map<String, Object> slots) {
        Object value = slots.get(STACK_KEY);
        if (value instanceof List<?> list) {
            List<Map<String, Object>> stack = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> frame = new LinkedHashMap<>();
                    map.forEach((k, v) -> frame.put(String.valueOf(k), v));
                    stack.add(frame);
                }
            }
            return stack;
        }
        return new ArrayList<>();
    }

    private Map<String, Object> parseSlots(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception e) {
            log.warn("[SOP] Ignoring malformed slots JSON: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    public String describeStatus(String conversationId) {
        RuntimeContext ctx = load(conversationId).orElse(null);
        if (ctx == null) {
            return "当前会话没有活动 SOP。";
        }
        String nodeName = ctx.node() != null ? ctx.node().getName() : ctx.state().getNodeId();
        String version = ctx.sop().getVersion() == null ? "" : ctx.sop().getVersion();
        String branch = ctx.state().getBranchId() != null ? "（员工级分支）" : "";
        return "SOP: " + ctx.sop().getName()
                + " | 版本: " + version + branch
                + " | 状态: " + ctx.state().getStatus()
                + " | 节点: " + nodeName
                + " | 槽位: " + renderSlots(ctx.slots());
    }

    /** Lowercased node id used by tool guards; exposed for tests. */
    public static String normalizeNodeId(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}