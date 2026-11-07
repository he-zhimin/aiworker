package com.aiworker.agent.graph.executor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import com.aiworker.agent.AgentToolSet;
import com.aiworker.agent.delegation.SubagentSandbox;
import com.aiworker.tool.builtin.DelegationContext;
import com.aiworker.tool.guard.ToolGuard;
import com.aiworker.tool.guard.ToolGuardResult;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1-2 完整版：禁用工具集来自图状态里的 {@link SubagentSandbox}，不再依赖
 * 线程绑定的 {@code DelegationContext}。这里模拟"执行线程上委派上下文为空"
 * 的场景（正是 executor/虚拟线程跳变后的真实状态），验证守卫仍然生效。
 */
class ToolExecutionExecutorSandboxTest {

    @AfterEach
    void cleanup() {
        while (DelegationContext.currentDepth() > 0) {
            DelegationContext.exit();
        }
    }

    private ToolExecutionExecutor newExecutor(ToolCallback callback) {
        AgentToolSet toolSet = AgentToolSet.fromCallbacks(List.of(), List.of(callback));
        ToolGuard alwaysAllow = (n, a) -> ToolGuardResult.allow();
        return new ToolExecutionExecutor(toolSet, alwaysAllow, null, null);
    }

    private static ToolCallback stub(String name, String result) {
        ToolDefinition def = ToolDefinition.builder()
                .name(name).description("test " + name)
                .inputSchema("{\"type\":\"object\",\"properties\":{}}").build();
        ToolMetadata md = ToolMetadata.builder().returnDirect(false).build();
        return new ToolCallback() {
            @Override public ToolDefinition getToolDefinition() { return def; }
            @Override public ToolMetadata getToolMetadata() { return md; }
            @Override public String call(String arguments) { return result; }
            @Override public String call(String arguments, ToolContext ctx) { return result; }
        };
    }

    @Test
    @DisplayName("委派上下文为空时，sandbox 的 deny 集仍然拦截工具")
    void sandboxDeniesEvenWhenThreadLocalIsEmpty() {
        assertEquals(0, DelegationContext.currentDepth(), "precondition: empty thread context");
        ToolExecutionExecutor executor = newExecutor(stub("search", "SHOULD-NOT-RUN"));

        SubagentSandbox sandbox = new SubagentSandbox(
                1, "parent-conv", "root-conv", "sa-1", Set.of("search"), false);

        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall("c1", "function", "search", "{}");
        ToolExecutionExecutor.ToolExecutionResult result = executor.execute(
                List.of(call), "conv-1", "agent-1", false, "user-1", null,
                com.aiworker.agent.context.ChatOrigin.EMPTY, sandbox);

        assertEquals(1, result.responses().size());
        String body = result.responses().get(0).responseData();
        assertTrue(body.contains("不允许使用工具"), "deny guard must fire from the sandbox");
        assertEquals(false, body.contains("SHOULD-NOT-RUN"), "tool must not have executed");
    }

    @Test
    @DisplayName("无 sandbox 且非委派上下文时工具正常执行")
    void topLevelRunExecutesNormally() {
        ToolExecutionExecutor executor = newExecutor(stub("search", "OK-RESULT"));
        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall("c1", "function", "search", "{}");

        ToolExecutionExecutor.ToolExecutionResult result = executor.execute(
                List.of(call), "conv-1", "agent-1", false, "user-1", null,
                com.aiworker.agent.context.ChatOrigin.EMPTY, null);

        assertEquals(1, result.responses().size());
        assertTrue(result.responses().get(0).responseData().contains("OK-RESULT"));
    }

    @Test
    @DisplayName("sandbox 为顶层（depth=0）时不拦截，即便 deniedTools 非空")
    void rootSandboxDoesNotGate() {
        ToolExecutionExecutor executor = newExecutor(stub("search", "OK-RESULT"));
        SubagentSandbox root = new SubagentSandbox(0, null, null, null, Set.of("search"), false);

        AssistantMessage.ToolCall call = new AssistantMessage.ToolCall("c1", "function", "search", "{}");
        ToolExecutionExecutor.ToolExecutionResult result = executor.execute(
                List.of(call), "conv-1", "agent-1", false, "user-1", null,
                com.aiworker.agent.context.ChatOrigin.EMPTY, root);

        assertTrue(result.responses().get(0).responseData().contains("OK-RESULT"));
    }
}