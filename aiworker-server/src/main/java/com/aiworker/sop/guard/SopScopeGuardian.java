package com.aiworker.sop.guard;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import com.aiworker.sop.service.SopStateService;
import com.aiworker.tool.guard.guardian.ToolGuardGuardian;
import com.aiworker.tool.guard.model.GuardCategory;
import com.aiworker.tool.guard.model.GuardDecision;
import com.aiworker.tool.guard.model.GuardFinding;
import com.aiworker.tool.guard.model.GuardSeverity;
import com.aiworker.tool.guard.model.ToolInvocationContext;

import java.util.List;
import java.util.Set;

/**
 * Runtime enforcement of a SOP node's tool allowlist.
 *
 * <p>The reasoning node already hides disallowed tools from the model. This
 * guardian is the defense-in-depth layer: a hallucinated tool call for a tool
 * the node did not advertise is blocked before execution.
 */
@Component
@RequiredArgsConstructor
public class SopScopeGuardian implements ToolGuardGuardian {

    /**
     * Tools that must remain callable regardless of the node: progressive
     * disclosure plumbing and the SOP control surface itself.
     */
    private static final Set<String> ALWAYS_ALLOWED = Set.of(
            "enable_tool", "tool_search", "tool_describe", "tool_call",
            "load_skill", "sop_status", "sop_advance", "sop_handoff");

    private final SopStateService stateService;

    @Override
    public boolean supports(ToolInvocationContext context) {
        return context != null && context.conversationId() != null
                && !context.conversationId().isBlank();
    }

    @Override
    public List<GuardFinding> evaluate(ToolInvocationContext context) {
        Set<String> allowed = stateService.allowedToolNames(context.conversationId());
        if (allowed == null) {
            return List.of();
        }
        String toolName = context.toolName();
        if (toolName == null || toolName.isBlank()
                || ALWAYS_ALLOWED.contains(toolName)
                || allowed.contains(toolName)) {
            return List.of();
        }
        return List.of(new GuardFinding(
                "sop.node.tool_scope",
                GuardSeverity.HIGH,
                GuardCategory.RESOURCE_ABUSE,
                "SOP 节点工具越权",
                "当前 SOP 节点未授权调用工具 " + toolName,
                "请先推进到允许该工具的节点，或由流程负责人更新节点配置。",
                toolName,
                null,
                null,
                null,
                GuardDecision.BLOCK));
    }

    @Override
    public boolean alwaysRun() {
        return true;
    }

    @Override
    public int priority() {
        return 300;
    }
}