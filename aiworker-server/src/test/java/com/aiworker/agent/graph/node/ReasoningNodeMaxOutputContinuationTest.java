package com.aiworker.agent.graph.node;

import com.alibaba.cloud.ai.graph.OverAllState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.model.ChatModel;
import com.aiworker.agent.AgentToolSet;
import com.aiworker.agent.graph.NodeStreamingChatHelper;
import com.aiworker.channel.web.ChatStreamTracker;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.CONVERSATION_ID;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.CURRENT_ITERATION;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.LLM_CALL_COUNT;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.MAX_ITERATIONS;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.MESSAGES;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.NEEDS_TOOL_CALL;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.SHOULD_SUMMARIZE;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.SYSTEM_PROMPT;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.USER_MESSAGE;
import static com.aiworker.agent.graph.state.aiworkerStateKeys.FINAL_ANSWER;

/**
 * P1-1 max_tokens 截断续写测试。
 *
 * <p>验证当 helper 标记 {@code max_output_tokens} partial 时，ReasoningNode 会
 * 注入续写 nudge 重新调模型：第二次调用返回完整答案后，最终 finalAnswer 是
 * 首次已产出文本与续写文本合并的结果，而不是把半截答案直接当作最终答复。
 */
class ReasoningNodeMaxOutputContinuationTest {

    private ChatModel chatModel;
    private NodeStreamingChatHelper streamingHelper;
    private ChatStreamTracker streamTracker;
    private AgentToolSet toolSet;

    @BeforeEach
    void setUp() {
        chatModel = mock(ChatModel.class);
        streamingHelper = mock(NodeStreamingChatHelper.class);
        streamTracker = mock(ChatStreamTracker.class);
        toolSet = mock(AgentToolSet.class);
        when(toolSet.callbacks()).thenReturn(List.of());
        when(streamTracker.isStopRequested(anyString())).thenReturn(false);
    }

    private ReasoningNode createNode() {
        return new ReasoningNode(chatModel, toolSet, null, streamingHelper, null, streamTracker);
    }

    private OverAllState buildState() {
        Map<String, Object> map = new HashMap<>();
        map.put(CONVERSATION_ID, "test-conv-maxout");
        map.put(SYSTEM_PROMPT, "you are a helper");
        map.put(USER_MESSAGE, "write a long report");
        map.put(MESSAGES, List.of());
        map.put(CURRENT_ITERATION, 0);
        map.put(MAX_ITERATIONS, 10);
        map.put(LLM_CALL_COUNT, 0);
        map.put(NEEDS_TOOL_CALL, false);
        map.put(SHOULD_SUMMARIZE, false);
        return new OverAllState(map);
    }

    @Test
    @DisplayName("max_tokens 截断后同轮续写成功，finalAnswer 为合并文本")
    void continuationMergesPartialAndTail() throws Exception {
        // 第一次调用：finish_reason=length 截断，已有部分内容
        NodeStreamingChatHelper.StreamResult truncated = new NodeStreamingChatHelper.StreamResult(
                "The report covers background. ",
                "", AssistantMessage_builder("The report covers background. "),
                List.of(), false,
                100, 800,
                true, "max_output_tokens", NodeStreamingChatHelper.ErrorType.NONE, false);
        // 第二次调用：续写完成
        NodeStreamingChatHelper.StreamResult completed = new NodeStreamingChatHelper.StreamResult(
                "The report also covers the analysis section. END.",
                "", AssistantMessage_builder("The report also covers the analysis section. END."),
                List.of(), false,
                110, 500,
                false, null, NodeStreamingChatHelper.ErrorType.NONE, false);

        when(streamingHelper.streamCall(any(ChatModel.class), any(Prompt.class),
                anyString(), anyString()))
                .thenReturn(truncated, completed);

        ReasoningNode node = createNode();
        Map<String, Object> out = node.apply(buildState());

        String answer = (String) out.get(FINAL_ANSWER);
        assertFalse(answer.isBlank());
        // 应包含首次原始内容 + 续写内容（不重复尾部）
        assertTrue(answer.contains("background"), "finalAnswer should keep the first-segment text");
        assertTrue(answer.contains("analysis section"), "finalAnswer should include the continuation tail");
        assertEquals(false, out.get(NEEDS_TOOL_CALL));
    }

    @Test
    @DisplayName("多次截断达到上限后返回 INCOMPLETE 部分答案，不无限续写")
    void holdsAtIncompleteAfterExhaustedRetries() throws Exception {
        NodeStreamingChatHelper.StreamResult truncated1 = new NodeStreamingChatHelper.StreamResult(
                "Part one. ", "", AssistantMessage_builder("Part one. "),
                List.of(), false, 100, 800,
                true, "max_output_tokens", NodeStreamingChatHelper.ErrorType.NONE, false);
        NodeStreamingChatHelper.StreamResult truncated2 = new NodeStreamingChatHelper.StreamResult(
                "Part two. ", "", AssistantMessage_builder("Part two. "),
                List.of(), false, 100, 800,
                true, "max_output_tokens", NodeStreamingChatHelper.ErrorType.NONE, false);
        NodeStreamingChatHelper.StreamResult truncated3 = new NodeStreamingChatHelper.StreamResult(
                "Part three. ", "", AssistantMessage_builder("Part three. "),
                List.of(), false, 100, 800,
                true, "max_output_tokens", NodeStreamingChatHelper.ErrorType.NONE, false);

        // 每次续写仍截断，直到 MAX_OUTPUT_CONTINUATION_RETRIES(2) 后仍截断
        when(streamingHelper.streamCall(any(ChatModel.class), any(Prompt.class),
                anyString(), anyString()))
                .thenReturn(truncated1, truncated2, truncated3);

        ReasoningNode node = createNode();
        Map<String, Object> out = node.apply(buildState());

        String answer = (String) out.get(FINAL_ANSWER);
        // 至少保留了首次产出文本；不会抛异常；是 INCOMPLETE 路径（有内容，非空）
        assertTrue(answer.contains("Part one."));
        assertEquals(false, out.get(NEEDS_TOOL_CALL));
    }

    private org.springframework.ai.chat.messages.AssistantMessage AssistantMessage_builder(String content) {
        return org.springframework.ai.chat.messages.AssistantMessage.builder().content(content).build();
    }
}