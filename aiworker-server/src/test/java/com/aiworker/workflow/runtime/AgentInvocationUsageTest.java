package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.PebbleSubsetEvaluator;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.telemetry.RunTelemetryRecorder;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that LLM usage produced by the invoker flows both into the
 * {@link StepResult} (so the store can persist token columns) and into one
 * {@code LLM} telemetry row attributed to the run and node.
 */
class AgentInvocationUsageTest {

    @Test
    void usageFlowsIntoStepResultAndTelemetry() {
        AgentInvoker invoker = new AgentInvoker() {
            @Override
            public String invoke(long agentId, String prompt, String conversationId) {
                throw new AssertionError("AgentStepExecutor must prefer invokeWithUsage");
            }

            @Override
            public AgentInvocation invokeWithUsage(long agentId, String prompt, String conversationId) {
                return new AgentInvocation("ok", 10, 5, 2, 1, 3, "qwen-max", "dashscope");
            }

            @Override
            public Long resolveAgentId(long workspaceId, String agentName) {
                return null;
            }
        };
        PayloadStore payloads = mock(PayloadStore.class);
        when(payloads.storeString(anyLong(), anyString(), anyString())).thenReturn("mwf://out");
        RunTelemetryMapper telemetry = mock(RunTelemetryMapper.class);
        RunTelemetryRecorder recorder = new RunTelemetryRecorder(telemetry,
                mock(com.aiworker.workflow.repository.WorkflowRunMapper.class));
        AgentStepExecutor executor = new AgentStepExecutor(invoker, new PebbleSubsetEvaluator(),
                payloads, new ObjectMapper(), recorder);

        WorkflowStep step = new WorkflowStep("build", "builder", 5L, "", null, 60, null,
                null, "text");
        WorkflowRunContext context = new WorkflowRunContext(42L, 7L, 1L, 2L, Map.of());

        StepResult result = executor.run(step, context);

        assertEquals(StepResult.State.SUCCEEDED, result.state());
        assertNotNull(result.usage());
        assertEquals(10L, result.usage().promptTokens());
        assertEquals(5L, result.usage().completionTokens());
        assertEquals(2L, result.usage().cacheReadTokens());
        assertEquals(1L, result.usage().cacheWriteTokens());
        assertEquals(3L, result.usage().reasoningTokens());
        assertEquals("qwen-max", result.usage().runtimeModel());
        assertEquals("dashscope", result.usage().runtimeProvider());

        ArgumentCaptor<RunTelemetryEntity> captor = ArgumentCaptor.forClass(RunTelemetryEntity.class);
        verify(telemetry).insert(captor.capture());
        RunTelemetryEntity row = captor.getValue();
        assertEquals(TelemetryCategory.LLM, row.getCategory());
        assertEquals(42L, row.getRunId());
        assertEquals(7L, row.getWorkspaceId());
        assertEquals("build", row.getNodeName());
        assertEquals("qwen-max", row.getModel());
        assertEquals("dashscope", row.getProvider());
        assertEquals(10L, row.getPromptTokens());
        assertEquals("succeeded", row.getState());
    }

    @Test
    void defaultInvokerMappingDelegatesToInvokeWithZeroUsage() {
        AgentInvoker invoker = new AgentInvoker() {
            @Override
            public String invoke(long agentId, String prompt, String conversationId) {
                return "plain";
            }

            @Override
            public Long resolveAgentId(long workspaceId, String agentName) {
                return null;
            }
        };

        AgentInvocation invocation = invoker.invokeWithUsage(1L, "p", "c");

        assertEquals("plain", invocation.content());
        assertEquals(0L, invocation.promptTokens());
        assertEquals(0L, invocation.completionTokens());
        assertEquals(0L, invocation.cacheReadTokens());
        assertEquals(0L, invocation.cacheWriteTokens());
        assertEquals(0L, invocation.reasoningTokens());
    }
}
