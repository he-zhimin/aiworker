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
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Loads a run's facts, scores it and persists the evaluation plus the
 * engine's suggestions. Cross-workspace run ids answer as not found so
 * tenants cannot evaluate foreign runs.
 */
@Service
public class RunEvaluationService {

    private static final int RATIONALE_MAX = 500;

    private final WorkflowRunMapper runs;
    private final WorkflowRunStepMapper steps;
    private final WorkflowDagAttemptMapper attempts;
    private final WorkflowRunEventMapper events;
    private final RunTelemetryMapper telemetry;
    private final WorkflowRunArtifactMapper artifacts;
    private final RequirementDeliveryMapper deliveries;
    private final RunEvaluationMapper evaluations;
    private final RunSuggestionMapper suggestions;
    private final ObjectMapper mapper;
    private final SuggestionEngine engine;
    private final AuditEventService audit;

    public RunEvaluationService(WorkflowRunMapper runs, WorkflowRunStepMapper steps,
                                WorkflowDagAttemptMapper attempts, WorkflowRunEventMapper events,
                                RunTelemetryMapper telemetry, WorkflowRunArtifactMapper artifacts,
                                RequirementDeliveryMapper deliveries, RunEvaluationMapper evaluations,
                                RunSuggestionMapper suggestions, ObjectMapper mapper,
                                SuggestionEngine engine, AuditEventService audit) {
        this.runs = runs;
        this.steps = steps;
        this.attempts = attempts;
        this.events = events;
        this.telemetry = telemetry;
        this.artifacts = artifacts;
        this.deliveries = deliveries;
        this.evaluations = evaluations;
        this.suggestions = suggestions;
        this.mapper = mapper;
        this.engine = engine;
        this.audit = audit;
    }

    @Transactional
    public EvaluationResult evaluate(long workspaceId, long runId, Long actorId) {
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null || run.getWorkspaceId() != workspaceId) {
            throw new IllegalArgumentException("run not found: runId=" + runId
                    + ", workspaceId=" + workspaceId);
        }
        EvaluationInputs inputs = loadInputs(run);
        RunMetrics metrics = RunMetrics.compute(inputs);
        List<SuggestedChange> changes = engine.generate(inputs);

        Instant now = Instant.now();
        RunEvaluationEntity evaluation = new RunEvaluationEntity();
        evaluation.setId(IdWorker.getId());
        evaluation.setWorkspaceId(workspaceId);
        evaluation.setWorkflowId(run.getWorkflowId());
        evaluation.setRunId(runId);
        evaluation.setRevisionId(run.getRevisionId());
        evaluation.setMetricsJson(json(metrics));
        evaluation.setFindingsJson(json(changes));
        evaluation.setOverallScore(RunMetrics.overallScore(metrics));
        evaluation.setCreatedBy(actorId);
        evaluation.setCreateTime(now);
        evaluations.insert(evaluation);

        List<RunSuggestionEntity> persisted = new ArrayList<>(changes.size());
        for (SuggestedChange change : changes) {
            RunSuggestionEntity row = new RunSuggestionEntity();
            row.setId(IdWorker.getId());
            row.setEvaluationId(evaluation.getId());
            row.setWorkspaceId(workspaceId);
            row.setWorkflowId(run.getWorkflowId());
            row.setRunId(runId);
            row.setType(change.type().name());
            row.setTargetJson(json(change.target()));
            row.setPayloadJson(json(change.payload()));
            row.setRationale(cut(change.rationale()));
            row.setStatus("proposed");
            row.setCreateTime(now);
            suggestions.insert(row);
            persisted.add(row);
        }

        audit.record("run.evaluation.completed", "workflow_run", String.valueOf(runId),
                "Run evaluation", json(Map.of("score", evaluation.getOverallScore(),
                        "suggestions", persisted.size())), workspaceId);
        return new EvaluationResult(evaluation, persisted, metrics);
    }

    public RunEvaluationEntity latest(long workspaceId, long runId) {
        return evaluations.selectOne(new LambdaQueryWrapper<RunEvaluationEntity>()
                .eq(RunEvaluationEntity::getWorkspaceId, workspaceId)
                .eq(RunEvaluationEntity::getRunId, runId)
                .orderByDesc(RunEvaluationEntity::getCreateTime)
                .last("LIMIT 1"));
    }

    public RunEvaluationEntity get(long workspaceId, long evaluationId) {
        RunEvaluationEntity row = evaluations.selectById(evaluationId);
        if (row == null || row.getWorkspaceId() == null || row.getWorkspaceId() != workspaceId) {
            return null;
        }
        return row;
    }

    public List<RunSuggestionEntity> suggestions(long evaluationId) {
        return suggestions.selectList(new LambdaQueryWrapper<RunSuggestionEntity>()
                .eq(RunSuggestionEntity::getEvaluationId, evaluationId)
                .orderByAsc(RunSuggestionEntity::getId));
    }

    private EvaluationInputs loadInputs(WorkflowRunEntity run) {
        List<WorkflowRunStepEntity> stepRows = steps.selectList(
                new LambdaQueryWrapper<WorkflowRunStepEntity>()
                        .eq(WorkflowRunStepEntity::getRunId, run.getId()));
        List<WorkflowDagAttemptEntity> attemptRows = attempts.selectList(
                new LambdaQueryWrapper<WorkflowDagAttemptEntity>()
                        .eq(WorkflowDagAttemptEntity::getRunId, run.getId()));
        List<WorkflowRunEventEntity> eventRows = events.selectList(
                new LambdaQueryWrapper<WorkflowRunEventEntity>()
                        .eq(WorkflowRunEventEntity::getRunId, run.getId()));
        List<RunTelemetryEntity> telemetryRows = telemetry.selectList(
                new LambdaQueryWrapper<RunTelemetryEntity>()
                        .eq(RunTelemetryEntity::getRunId, run.getId()));
        List<WorkflowRunArtifactEntity> artifactRows = artifacts.selectList(
                new LambdaQueryWrapper<WorkflowRunArtifactEntity>()
                        .eq(WorkflowRunArtifactEntity::getRunId, run.getId())
                        .eq(WorkflowRunArtifactEntity::getWorkspaceId, run.getWorkspaceId()));
        List<RequirementDeliveryEntity> deliveryRows = deliveries.selectList(
                new LambdaQueryWrapper<RequirementDeliveryEntity>()
                        .eq(RequirementDeliveryEntity::getWorkflowRunId, run.getId())
                        .eq(RequirementDeliveryEntity::getWorkspaceId, run.getWorkspaceId()));

        List<EvaluationInputs.StepFact> stepFacts = new ArrayList<>();
        for (WorkflowRunStepEntity row : stepRows) {
            stepFacts.add(new EvaluationInputs.StepFact(row.getStepName(), row.getAgentId(),
                    row.getState(), row.getDurationMs(), longOf(row.getTokenInput()),
                    longOf(row.getTokenOutput())));
        }
        List<EvaluationInputs.AttemptFact> attemptFacts = new ArrayList<>();
        for (WorkflowDagAttemptEntity row : attemptRows) {
            attemptFacts.add(new EvaluationInputs.AttemptFact(row.getNodeName(), row.getAttemptNo(),
                    row.getReworkNo(), row.getState()));
        }
        List<EvaluationInputs.ToolFact> toolFacts = new ArrayList<>();
        List<EvaluationInputs.LlmFact> llmFacts = new ArrayList<>();
        EvaluationInputs.RunTiming timing = new EvaluationInputs.RunTiming(0L, 0L);
        for (RunTelemetryEntity row : telemetryRows) {
            if (row.getCategory() == TelemetryCategory.TOOL) {
                toolFacts.add(new EvaluationInputs.ToolFact(row.getNodeName(), row.getToolName(),
                        row.getArgsHash(), "succeeded".equalsIgnoreCase(row.getState())));
            } else if (row.getCategory() == TelemetryCategory.LLM) {
                llmFacts.add(new EvaluationInputs.LlmFact(row.getNodeName(), row.getState(),
                        nz(row.getPromptTokens()), nz(row.getCompletionTokens()),
                        nz(row.getCacheReadTokens()), nz(row.getCacheWriteTokens())));
            } else if (row.getCategory() == TelemetryCategory.RUN) {
                timing = new EvaluationInputs.RunTiming(nz(row.getDurationMs()), nz(row.getQueueWaitMs()));
            }
        }
        List<EvaluationInputs.GateFact> gateFacts = new ArrayList<>();
        for (WorkflowRunEventEntity row : eventRows) {
            EvaluationInputs.GateFact fact = gateFactOf(row);
            if (fact != null) gateFacts.add(fact);
        }
        List<EvaluationInputs.ArtifactFact> artifactFacts = new ArrayList<>();
        for (WorkflowRunArtifactEntity row : artifactRows) {
            artifactFacts.add(new EvaluationInputs.ArtifactFact(row.getRelativePath(), row.getRequired()));
        }
        List<EvaluationInputs.DeliveryFact> deliveryFacts = new ArrayList<>();
        for (RequirementDeliveryEntity row : deliveryRows) {
            deliveryFacts.add(new EvaluationInputs.DeliveryFact(
                    "merged".equalsIgnoreCase(row.getState())));
        }

        return new EvaluationInputs(run.getWorkspaceId(), run.getWorkflowId(), run.getRevisionId(),
                run.getId(), run.getState(), run.getCurrentReworkNo(), stepFacts, attemptFacts,
                toolFacts, llmFacts, gateFacts, artifactFacts, deliveryFacts, timing);
    }

    private EvaluationInputs.GateFact gateFactOf(WorkflowRunEventEntity row) {
        if (row.getEventType() == null || !row.getEventType().startsWith("gate_")) return null;
        JsonNode payload = parse(row.getPayloadJson());
        Long gateId = payload.hasNonNull("gateId") ? payload.get("gateId").asLong() : null;
        String gateName = payload.hasNonNull("gateName") ? payload.get("gateName").asText() : null;
        String phase = payload.hasNonNull("gateStage") ? payload.get("gateStage").asText() : null;
        boolean timedOut = payload.path("timedOut").asBoolean(false);
        return new EvaluationInputs.GateFact(row.getNodeName(), gateId, gateName, phase,
                row.getEventType(), timedOut, 0L);
    }

    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) return mapper.createObjectNode();
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("invalid run event payload: " + e.getOriginalMessage(), e);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize evaluation payload", e);
        }
    }

    private static String cut(String value) {
        if (value == null) return "";
        return value.length() <= RATIONALE_MAX ? value : value.substring(0, RATIONALE_MAX);
    }

    private static long nz(Long value) {
        return value == null ? 0L : value;
    }

    private static Long longOf(Integer value) {
        return value == null ? null : value.longValue();
    }

    public record EvaluationResult(RunEvaluationEntity evaluation,
                                   List<RunSuggestionEntity> suggestions,
                                   RunMetrics metrics) {
    }
}
