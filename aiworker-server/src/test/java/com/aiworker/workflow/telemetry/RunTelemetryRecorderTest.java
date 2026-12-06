package com.aiworker.workflow.telemetry;

import com.aiworker.cost.model.UsageTokens;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.runtime.WorkflowLease;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunTelemetryRecorderTest {

    @Mock RunTelemetryMapper telemetry;
    @Mock WorkflowRunMapper runs;
    @InjectMocks RunTelemetryRecorder recorder;

    @Test
    void toolConversationAttributionParsesRunAndNode() {
        when(runs.selectById(42L)).thenReturn(run(42L, 7L));
        String conversationId = "wf-run-42-step-build-3f2a6b1c-1111-2222-3333-444455556666";

        recorder.recordTool(conversationId, "read_file", "abc123", 150, true, null);

        RunTelemetryEntity row = captured();
        assertEquals(TelemetryCategory.TOOL, row.getCategory());
        assertEquals(42L, row.getRunId());
        assertEquals(7L, row.getWorkspaceId());
        assertEquals("build", row.getNodeName());
        assertEquals("read_file", row.getToolName());
        assertEquals("abc123", row.getArgsHash());
        assertEquals("succeeded", row.getState());
        assertEquals(150L, row.getDurationMs());
    }

    @Test
    void nonWorkflowConversationIsIgnored() {
        recorder.recordTool("chat-99", "read_file", "abc123", 10, true, null);

        verify(telemetry, never()).insert(any(RunTelemetryEntity.class));
        verify(runs, never()).selectById(any());
    }

    @Test
    void sensitiveErrorTextIsMaskedAndTruncated() {
        recorder.recordLlm(42L, 7L, "build", "dashscope", "qwen-max",
                new UsageTokens(10, 5, 2, 1, 3), 88, "PROVIDER_ERROR",
                "boom api_key=sk-live-123 token: abcdef " + "x".repeat(600));

        RunTelemetryEntity row = captured();
        assertEquals(TelemetryCategory.LLM, row.getCategory());
        assertEquals("dashscope", row.getProvider());
        assertEquals("qwen-max", row.getModel());
        assertEquals(10L, row.getPromptTokens());
        assertEquals(5L, row.getCompletionTokens());
        assertEquals(2L, row.getCacheReadTokens());
        assertEquals(1L, row.getCacheWriteTokens());
        assertEquals(3L, row.getReasoningTokens());
        assertEquals("failed", row.getState());
        assertFalse(row.getErrorMessage().contains("sk-live-123"), row.getErrorMessage());
        assertTrue(row.getErrorMessage().contains("api_key=***"), row.getErrorMessage());
        assertTrue(row.getErrorMessage().length() <= 500, "length=" + row.getErrorMessage().length());
    }

    @Test
    void gateRowCarriesDefinitionAndOutcome() {
        recorder.recordGate(new WorkflowLease(42L, 7L, "owner", 3L, Instant.now()),
                "review", 99L, "unit-tests", "before_publish", "gate_failed", 250);

        RunTelemetryEntity row = captured();
        assertEquals(TelemetryCategory.GATE, row.getCategory());
        assertEquals(99L, row.getGateId());
        assertEquals("unit-tests", row.getGateName());
        assertEquals("before_publish", row.getPhase());
        assertEquals("gate_failed", row.getState());
        assertEquals(250L, row.getDurationMs());
    }

    @Test
    void runRowCarriesTimingBuckets() {
        recorder.recordRun(new WorkflowLease(42L, 7L, "owner", 3L, Instant.now()),
                "succeeded", 5_000, 1_200);

        RunTelemetryEntity row = captured();
        assertEquals(TelemetryCategory.RUN, row.getCategory());
        assertEquals("succeeded", row.getState());
        assertEquals(5_000L, row.getDurationMs());
        assertEquals(1_200L, row.getQueueWaitMs());
        assertNull(row.getToolName());
    }

    private RunTelemetryEntity captured() {
        ArgumentCaptor<RunTelemetryEntity> captor = ArgumentCaptor.forClass(RunTelemetryEntity.class);
        verify(telemetry).insert(captor.capture());
        return captor.getValue();
    }

    private static WorkflowRunEntity run(long id, long workspaceId) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(id);
        run.setWorkspaceId(workspaceId);
        return run;
    }
}
