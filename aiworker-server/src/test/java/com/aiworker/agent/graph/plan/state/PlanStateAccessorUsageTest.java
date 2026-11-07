package com.aiworker.agent.graph.plan.state;

import com.alibaba.cloud.ai.graph.OverAllState;
import org.junit.jupiter.api.Test;
import com.aiworker.agent.graph.NodeStreamingChatHelper;
import com.aiworker.agent.graph.state.aiworkerStateKeys;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlanStateAccessorUsageTest {

    @Test
    void mergeUsageAlsoIncrementsSharedLlmCallCount() {
        Map<String, Object> state = new HashMap<>();
        state.put(aiworkerStateKeys.PROMPT_TOKENS, 10);
        state.put(aiworkerStateKeys.COMPLETION_TOKENS, 20);
        state.put(aiworkerStateKeys.LLM_CALL_COUNT, 2);
        NodeStreamingChatHelper.StreamResult result =
                new NodeStreamingChatHelper.StreamResult("ok", "", null, List.of(), false, 3, 4);

        Map<String, Object> output = PlanStateAccessor.output()
                .mergeUsage(new OverAllState(state), result)
                .build();

        assertEquals(13, output.get(aiworkerStateKeys.PROMPT_TOKENS));
        assertEquals(24, output.get(aiworkerStateKeys.COMPLETION_TOKENS));
        assertEquals(3, output.get(aiworkerStateKeys.LLM_CALL_COUNT));
    }
}
