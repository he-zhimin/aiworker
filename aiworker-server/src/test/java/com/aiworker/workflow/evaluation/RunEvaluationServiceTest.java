package com.aiworker.workflow.evaluation;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.requirement.model.RequirementDeliveryEntity;
import com.aiworker.requirement.repository.RequirementDeliveryMapper;
import com.aiworker.workflow.evaluation.model.RunEvaluationEntity;
import com.aiworker.workflow.evaluation.model.RunSuggestionEntity;
import com.aiworker.workflow.evaluation.repository.RunEvaluationMapper;
import com.aiworker.workflow.evaluation.repository.RunSuggestionMapper;
import com.aiworker.workflow.model.WorkflowDagAttemptEntity;
import com.aiworker.workflow.model.WorkflowRunArtifactEntity;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.model.WorkflowRunEventEntity;
import com.aiworker.workflow.model.WorkflowRunStepEntity;
import com.aiworker.workflow.repository.WorkflowDagAttemptMapper;
import com.aiworker.workflow.repository.WorkflowRunArtifactMapper;
import com.aiworker.workflow.repository.WorkflowRunEventMapper;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.repository.WorkflowRunStepMapper;
import com.aiworker.workflow.telemetry.TelemetryCategory;
import com.aiworker.workflow.telemetry.model.RunTelemetryEntity;
import com.aiworker.workflow.telemetry.repository.RunTelemetryMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunEvaluationServiceTest {

    @Mock WorkflowRunMapper runs;
    @Mock WorkflowRunStepMapper steps;
    @Mock WorkflowDagAttemptMapper attempts;
    @Mock WorkflowRunEventMapper events;
    @Mock RunTelemetryMapper telemetry;
    @Mock WorkflowRunArtifactMapper artifacts;
    @Mock RequirementDeliveryMapper deliveries;
    @Mock RunEvaluationMapper evaluations;
    @Mock RunSuggestionMapper suggestions;
    @Mock AuditEventService audit;

    private RunEvaluationService service() {
        return new RunEvaluationService(runs, steps, attempts, events, telemetry, artifacts,
                deliveries, evaluations, suggestions, new ObjectMapper(), new SuggestionEngine(), audit);
    }

    @Test
    void evaluatePersistsMetricsSuggestionsAndAudit() {
        stubHealthyRun();

        RunEvaluationService.EvaluationResult result = service().evaluate(7L, 42L, 5L);

        ArgumentCaptor<RunEvaluationEntity> captor = ArgumentCaptor.forClass(RunEvaluationEntity.class);
        verify(evaluations).insert(captor.capture());
        RunEvaluationEntity row = captor.getValue();
        assertNotNull(row.getId());
        assertEquals(7L, row.getWorkspaceId());
        assertEquals(3L, row.getWorkflowId());
        assertEquals(42L, row.getRunId());
        assertEquals(2L, row.getRevisionId());
        assertEquals(5L, row.getCreatedBy());
        assertEquals(0, new BigDecimal("79.67").compareTo(row.getOverallScore()));
        String metricsJson = row.getMetricsJson();
        for (String key : List.of("controlFlow", "duration", "toolWaste", "tokenEfficiency",
                "errorRecovery", "deliveryCompleteness")) {
            assertTrue(metricsJson.contains("\"" + key + "\""), key + " missing from " + metricsJson);
        }
        assertNotNull(row.getFindingsJson());
        assertTrue(result.suggestions().isEmpty());
        verify(audit).record(eq("run.evaluation.completed"), eq("workflow_run"), eq("42"),
                anyString(), anyString(), eq(7L));
    }

    @Test
    void timedOutGateProducesRemoveSuggestion() {
        stubHealthyRun();
        when(events.selectList(any())).thenReturn(List.of(
                event("gate_failed", "build",
                        "{\"gateId\":9,\"gateName\":\"unit-tests\",\"gateStage\":\"before_publish\",\"timedOut\":true}")));
        when(suggestions.insert(any(RunSuggestionEntity.class))).thenAnswer(inv -> {
            inv.getArgument(0, RunSuggestionEntity.class).setId(2L);
            return 1;
        });

        RunEvaluationService.EvaluationResult result = service().evaluate(7L, 42L, null);

        assertEquals(1, result.suggestions().size());
        RunSuggestionEntity suggestion = result.suggestions().get(0);
        assertEquals("GATE_REMOVE", suggestion.getType());
        assertEquals("proposed", suggestion.getStatus());
        assertTrue(suggestion.getTargetJson().contains("\"gateId\":9"), suggestion.getTargetJson());
        assertTrue(suggestion.getTargetJson().contains("unit-tests"), suggestion.getTargetJson());
    }

    @Test
    void crossWorkspaceRunIsReportedAsNotFound() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(42L);
        run.setWorkspaceId(99L);
        when(runs.selectById(42L)).thenReturn(run);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service().evaluate(7L, 42L, 5L));

        assertTrue(ex.getMessage().contains("runId=42"), ex.getMessage());
        assertTrue(ex.getMessage().contains("workspaceId=7"), ex.getMessage());
        verify(evaluations, never()).insert(any(RunEvaluationEntity.class));
        verify(suggestions, never()).insert(any(RunSuggestionEntity.class));
    }

    private void stubHealthyRun() {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(42L);
        run.setWorkspaceId(7L);
        run.setWorkflowId(3L);
        run.setRevisionId(2L);
        run.setState("completed");
        run.setCurrentReworkNo(0);
        run.setCreateTime(LocalDateTime.of(2026, 3, 15, 10, 0));
        when(runs.selectById(42L)).thenReturn(run);

        WorkflowRunStepEntity build = new WorkflowRunStepEntity();
        build.setRunId(42L);
        build.setStepName("build");
        build.setAgentId(1L);
        build.setState("completed");
        build.setDurationMs(1_000L);
        WorkflowRunStepEntity review = new WorkflowRunStepEntity();
        review.setRunId(42L);
        review.setStepName("review");
        review.setAgentId(2L);
        review.setState("completed");
        review.setDurationMs(500L);
        when(steps.selectList(any())).thenReturn(List.of(build, review));

        WorkflowDagAttemptEntity attempt = new WorkflowDagAttemptEntity();
        attempt.setRunId(42L);
        attempt.setNodeName("build");
        attempt.setAttemptNo(1);
        attempt.setState("completed");
        when(attempts.selectList(any())).thenReturn(List.of(attempt));

        when(events.selectList(any())).thenReturn(List.of(
                event("gate_passed", "build",
                        "{\"gateId\":9,\"gateName\":\"unit-tests\",\"gateStage\":\"before_publish\"}")));

        RunTelemetryEntity llm = new RunTelemetryEntity();
        llm.setRunId(42L);
        llm.setCategory(TelemetryCategory.LLM);
        llm.setNodeName("build");
        llm.setPromptTokens(100L);
        llm.setCompletionTokens(20L);
        llm.setCacheReadTokens(0L);
        RunTelemetryEntity tool = new RunTelemetryEntity();
        tool.setRunId(42L);
        tool.setCategory(TelemetryCategory.TOOL);
        tool.setNodeName("build");
        tool.setToolName("shell");
        tool.setState("succeeded");
        RunTelemetryEntity runRow = new RunTelemetryEntity();
        runRow.setRunId(42L);
        runRow.setCategory(TelemetryCategory.RUN);
        runRow.setDurationMs(2_000L);
        runRow.setQueueWaitMs(100L);
        when(telemetry.selectList(any())).thenReturn(List.of(llm, tool, runRow));

        WorkflowRunArtifactEntity artifact = new WorkflowRunArtifactEntity();
        artifact.setRunId(42L);
        artifact.setRequired(true);
        artifact.setRelativePath("report.md");
        when(artifacts.selectList(any())).thenReturn(List.of(artifact));

        RequirementDeliveryEntity delivery = new RequirementDeliveryEntity();
        delivery.setState("merged");
        when(deliveries.selectList(any())).thenReturn(List.of(delivery));
    }

    private static WorkflowRunEventEntity event(String type, String node, String payload) {
        WorkflowRunEventEntity event = new WorkflowRunEventEntity();
        event.setRunId(42L);
        event.setEventType(type);
        event.setNodeName(node);
        event.setPayloadJson(payload);
        return event;
    }
}
