package com.aiworker.sop.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.sop.service.SopStateService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Agent-facing tools for the active SOP state machine.
 *
 * <p>The conversation id comes from {@link ChatOrigin} in the tool context, so
 * the model never has to know or invent it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SopTools {

    private final SopStateService stateService;
    private final ObjectMapper objectMapper;

    @Tool(description = """
            查看当前会话的活动 SOP 状态：SOP 名称、当前节点、已收集槽位。
            没有活动 SOP 时返回提示。仅在系统提示中出现 <active-sop> 时才有意义。
            """)
    public String sop_status(@Nullable ToolContext ctx) {
        String conversationId = conversationId(ctx);
        if (conversationId == null) {
            return "Error: no conversation context";
        }
        return stateService.describeStatus(conversationId);
    }

    @Tool(description = """
            把当前 SOP 推进到指定的下一节点，同时合并收集到的槽位。
            nextNodeId 必须来自 <active-sop> 中 "可达下一节点" 列表，不能跳到未列出的节点。
            slotsJson 是 JSON 对象，例如 {"order_id": "12345"}；没有新槽位时传 {}。
            """)
    public String sop_advance(
            @ToolParam(description = "目标节点 id，必须来自当前节点的可达下一节点列表") String nextNodeId,
            @ToolParam(description = "本轮收集到的槽位 JSON 对象，例如 {\"order_id\":\"123\"}", required = false)
            String slotsJson,
            @Nullable ToolContext ctx) {
        String conversationId = conversationId(ctx);
        if (conversationId == null) {
            return "Error: no conversation context";
        }
        if (nextNodeId == null || nextNodeId.isBlank()) {
            return "Error: nextNodeId is required";
        }
        Map<String, Object> slots = parseSlots(slotsJson);
        SopStateService.AdvanceResult result =
                stateService.advance(conversationId, nextNodeId.trim(), slots);
        return toJson(result);
    }

    @Tool(description = """
            把当前 SOP 转为等待人工处理（waiting_human）。用于节点无法自动完成、
            需要业务人员介入的场景。调用后应告知用户已转交人工。
            """)
    public String sop_handoff(
            @ToolParam(description = "转人工原因", required = false) String reason,
            @Nullable ToolContext ctx) {
        String conversationId = conversationId(ctx);
        if (conversationId == null) {
            return "Error: no conversation context";
        }
        stateService.handoff(conversationId);
        log.info("[SOP] Handoff requested conversation={} reason={}", conversationId, reason);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("status", SopStateService.STATUS_WAITING_HUMAN);
        result.put("message", "已转人工处理" + (reason == null || reason.isBlank() ? "" : "：" + reason));
        return toJson(result);
    }

    private String conversationId(ToolContext ctx) {
        ChatOrigin origin = ChatOrigin.from(ctx);
        return origin == null ? null : origin.conversationId();
    }

    private Map<String, Object> parseSlots(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return parsed == null ? Map.of() : parsed;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{\"ok\":false,\"message\":\"serialization failed\"}";
        }
    }
}