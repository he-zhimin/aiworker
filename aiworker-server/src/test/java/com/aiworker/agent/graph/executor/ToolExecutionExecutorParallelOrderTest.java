package com.aiworker.agent.graph.executor;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import com.aiworker.agent.AgentToolSet;
import com.aiworker.agent.GraphEventPublisher;
import com.aiworker.tool.guard.ToolGuard;
import com.aiworker.tool.guard.ToolGuardResult;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P1-4 测试：并行批里工具的图事件与响应必须按“原始调用顺序”回填，
 * 而不是按完成顺序（快工具先完成也不能插队）。
 */
class ToolExecutionExecutorParallelOrderTest {

    private ToolExecutionExecutor newExecutor(ToolCallback... callbacks) {
        AgentToolSet toolSet = AgentToolSet.fromCallbacks(List.of(), List.of(callbacks));
        ToolGuard alwaysAllow = (n, a) -> ToolGuardResult.allow();
        return new ToolExecutionExecutor(toolSet, alwaysAllow, null, null);
    }

    private static ToolCallback stub(String name, long sleepMs, String result) {
        ToolDefinition def = ToolDefinition.builder()
                .name(name)
                .description("test " + name)
                .inputSchema("{\"type\":\"object\",\"properties\":{}}")
                .build();
        ToolMetadata md = ToolMetadata.builder().returnDirect(false).build();
        return new ToolCallback() {
            @Override public ToolDefinition getToolDefinition() { return def; }
            @Override public ToolMetadata getToolMetadata() { return md; }
            @Override public String call(String arguments) { return call(arguments, null); }
            @Override public String call(String arguments, ToolContext ctx) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return result;
            }
        };
    }

    @Test
    @DisplayName("慢工具先调用：事件与响应仍按调用顺序，而非完成顺序")
    void eventsFollowInvocationOrderNotCompletionOrder() {
        // alpha is slow, beta is fast → completion order is beta, alpha.
        ToolCallback alpha = stub("alpha", 200, "A-result");
        ToolCallback beta = stub("beta", 5, "B-result");
        ToolExecutionExecutor executor = newExecutor(alpha, beta);

        List<AssistantMessage.ToolCall> calls = List.of(
                new AssistantMessage.ToolCall("c1", "function", "alpha", "{}"),
                new AssistantMessage.ToolCall("c2", "function", "beta", "{}"));

        ToolExecutionExecutor.ToolExecutionResult result =
                executor.execute(calls, "conv-1", "agent-1", false, "user-1", null);

        // Responses keep invocation order.
        assertEquals(2, result.responses().size());
        assertEquals("A-result", result.responses().get(0).responseData());
        assertEquals("B-result", result.responses().get(1).responseData());

        // tool_call_completed events must also follow invocation order.
        List<String> completedOrder = result.events().stream()
                .filter(e -> GraphEventPublisher.EVENT_TOOL_COMPLETE.equals(e.type()))
                .map(e -> String.valueOf(e.data().get("toolName")))
                .toList();
        assertEquals(List.of("alpha", "beta"), completedOrder,
                "parallel batch events must be applied in invocation order, not completion order");
    }
}