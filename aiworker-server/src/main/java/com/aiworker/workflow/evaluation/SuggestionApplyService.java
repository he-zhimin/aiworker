package com.aiworker.workflow.evaluation;

import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.quality.repository.AgentQualityGateMapper;
import com.aiworker.audit.service.AuditEventService;
import com.aiworker.workflow.evaluation.model.RunSuggestionEntity;
import com.aiworker.workflow.evaluation.repository.RunSuggestionMapper;
import com.aiworker.workflow.model.WorkflowEntity;
import com.aiworker.workflow.model.WorkflowRevisionEntity;
import com.aiworker.workflow.repository.WorkflowRevisionMapper;
import com.aiworker.workflow.service.WorkflowService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Applies an evaluation suggestion to the workflow definition or its agent's
 * quality gates, and rolls it back. Graph suggestions are published as a new
 * immutable revision; gate suggestions toggle rows bound to the target node's
 * agent. The pre-image is stored on the suggestion so rollback needs no
 * reconstruction, and repeated applies return the current state without
 * publishing again.
 */
@Service
public class SuggestionApplyService {

    private final RunSuggestionMapper suggestions;
    private final WorkflowService workflows;
    private final WorkflowRevisionMapper revisions;
    private final AgentQualityGateMapper gates;
    private final AgentQualityGateService gateService;
    private final ObjectMapper mapper;
    private final AuditEventService audit;

    public SuggestionApplyService(RunSuggestionMapper suggestions, WorkflowService workflows,
                                  WorkflowRevisionMapper revisions, AgentQualityGateMapper gates,
                                  AgentQualityGateService gateService, ObjectMapper mapper,
                                  AuditEventService audit) {
        this.suggestions = suggestions;
        this.workflows = workflows;
        this.revisions = revisions;
        this.gates = gates;
        this.gateService = gateService;
        this.mapper = mapper;
        this.audit = audit;
    }

    @Transactional
    public RunSuggestionEntity apply(long workspaceId, long suggestionId, Long actorId) {
        RunSuggestionEntity suggestion = load(workspaceId, suggestionId);
        if ("applied".equals(suggestion.getStatus())) {
            return suggestion;
        }
        if ("rolled_back".equals(suggestion.getStatus())) {
            throw new IllegalStateException("suggestion already rolled back: suggestionId="
                    + suggestionId + ", status=" + suggestion.getStatus());
        }
        SuggestionType type = typeOf(suggestion);
        switch (type) {
            case NODE_POLICY_UPDATE, ROLE_PROMPT_APPEND -> applyGraphPatch(suggestion, type, actorId);
            case GATE_ADD -> applyGateAdd(suggestion, workspaceId, actorId);
            case GATE_REMOVE -> applyGateRemove(suggestion, workspaceId, actorId);
        }
        return suggestion;
    }

    @Transactional
    public RunSuggestionEntity rollback(long workspaceId, long suggestionId, Long actorId) {
        RunSuggestionEntity suggestion = load(workspaceId, suggestionId);
        if (!"applied".equals(suggestion.getStatus())) {
            throw new IllegalStateException("suggestion is not applied: suggestionId="
                    + suggestionId + ", status=" + suggestion.getStatus());
        }
        SuggestionType type = typeOf(suggestion);
        switch (type) {
            case NODE_POLICY_UPDATE, ROLE_PROMPT_APPEND -> rollbackGraphPatch(suggestion, workspaceId, actorId);
            case GATE_ADD -> rollbackGateAdd(suggestion, workspaceId, actorId);
            case GATE_REMOVE -> rollbackGateRemove(suggestion, workspaceId, actorId);
        }
        return suggestion;
    }

    private void applyGraphPatch(RunSuggestionEntity suggestion, SuggestionType type, Long actorId) {
        String baseGraph = latestGraph(suggestion);
        JsonNode target = parse(suggestion.getTargetJson());
        JsonNode payload = parse(suggestion.getPayloadJson());
        String patched = patchGraph(baseGraph, type, target, payload, suggestion);
        WorkflowService.PublishOutcome outcome = workflows.publishGraph(
                suggestion.getWorkflowId(), suggestion.getWorkspaceId(), actorId, patched,
                "apply suggestion " + suggestion.getId() + " (" + type.name() + ")");
        ObjectNode rewritten = mapper.createObjectNode();
        rewritten.set("patch", payload);
        rewritten.put("preImageGraph", baseGraph);
        suggestion.setPayloadJson(rewritten.toString());
        markApplied(suggestion, actorId, outcome.revision().getId());
        audit("workflow.suggestion.applied", suggestion, outcome.revision().getId(), actorId);
    }

    private void rollbackGraphPatch(RunSuggestionEntity suggestion, long workspaceId, Long actorId) {
        String preImage = parse(suggestion.getPayloadJson()).path("preImageGraph").asText(null);
        if (preImage == null || preImage.isBlank()) {
            throw new IllegalStateException("suggestion payload has no pre-image graph: suggestionId="
                    + suggestion.getId());
        }
        WorkflowService.PublishOutcome outcome = workflows.publishGraph(
                suggestion.getWorkflowId(), workspaceId, actorId, preImage,
                "rollback suggestion " + suggestion.getId());
        markRolledBack(suggestion, actorId, outcome.revision().getId());
        audit("workflow.suggestion.rolled_back", suggestion, outcome.revision().getId(), actorId);
    }

    private void applyGateAdd(RunSuggestionEntity suggestion, long workspaceId, Long actorId) {
        JsonNode target = parse(suggestion.getTargetJson());
        JsonNode payload = parse(suggestion.getPayloadJson());
        String nodeName = target.path("nodeName").asText(null);
        ObjectNode step = findStep(latestGraph(suggestion), nodeName, suggestion);
        long agentId = step.path("agentId").asLong(0);
        if (agentId <= 0) {
            throw new IllegalArgumentException("workflow step has no agent binding: nodeName="
                    + nodeName + ", workflowId=" + suggestion.getWorkflowId());
        }
        AgentQualityGateService.GateDefinition definition = new AgentQualityGateService.GateDefinition(
                payload.path("name").asText(null),
                payload.path("mode").asText(null),
                payload.path("stage").asText("before_publish"),
                payload.path("onFailure").asText("warn"),
                payload.path("executionScope").asText("run"),
                payload.hasNonNull("commandText") ? payload.get("commandText").asText() : null,
                payload.hasNonNull("timeoutSecs") ? payload.get("timeoutSecs").asInt() : 60,
                true, 0);
        AgentQualityGateEntity gate = gateService.create(agentId, workspaceId, definition);
        ObjectNode rewritten = mapper.createObjectNode();
        rewritten.set("patch", payload);
        rewritten.put("createdGateId", gate.getId());
        suggestion.setPayloadJson(rewritten.toString());
        markApplied(suggestion, actorId, null);
        audit("workflow.suggestion.applied", suggestion, null, actorId);
    }

    private void rollbackGateAdd(RunSuggestionEntity suggestion, long workspaceId, Long actorId) {
        long gateId = parse(suggestion.getPayloadJson()).path("createdGateId").asLong(0);
        if (gateId <= 0) {
            throw new IllegalStateException("suggestion payload has no createdGateId: suggestionId="
                    + suggestion.getId());
        }
        AgentQualityGateEntity gate = requireGate(workspaceId, gateId);
        gate.setEnabled(false);
        gate.setUpdateTime(Instant.now());
        gates.updateById(gate);
        markRolledBack(suggestion, actorId, null);
        audit("workflow.suggestion.rolled_back", suggestion, null, actorId);
    }

    private void applyGateRemove(RunSuggestionEntity suggestion, long workspaceId, Long actorId) {
        long gateId = gateIdOf(suggestion);
        AgentQualityGateEntity gate = gateService.find(workspaceId, gateId);
        if (gate == null) {
            throw new IllegalArgumentException("quality gate not found: gateId=" + gateId
                    + ", workspaceId=" + workspaceId);
        }
        gate.setEnabled(false);
        gate.setUpdateTime(Instant.now());
        gates.updateById(gate);
        markApplied(suggestion, actorId, null);
        audit("workflow.suggestion.applied", suggestion, null, actorId);
    }

    private void rollbackGateRemove(RunSuggestionEntity suggestion, long workspaceId, Long actorId) {
        long gateId = gateIdOf(suggestion);
        AgentQualityGateEntity gate = requireGate(workspaceId, gateId);
        gate.setEnabled(true);
        gate.setUpdateTime(Instant.now());
        gates.updateById(gate);
        markRolledBack(suggestion, actorId, null);
        audit("workflow.suggestion.rolled_back", suggestion, null, actorId);
    }

    private long gateIdOf(RunSuggestionEntity suggestion) {
        JsonNode target = parse(suggestion.getTargetJson());
        long gateId = target.path("gateId").asLong(0);
        if (gateId <= 0) {
            throw new IllegalArgumentException("suggestion target missing gateId: suggestionId="
                    + suggestion.getId());
        }
        return gateId;
    }

    private AgentQualityGateEntity requireGate(long workspaceId, long gateId) {
        AgentQualityGateEntity gate = gates.selectById(gateId);
        if (gate == null || gate.getWorkspaceId() == null || gate.getWorkspaceId() != workspaceId) {
            throw new IllegalArgumentException("quality gate not found: gateId=" + gateId
                    + ", workspaceId=" + workspaceId);
        }
        return gate;
    }

    private String latestGraph(RunSuggestionEntity suggestion) {
        WorkflowEntity workflow = workflows.get(suggestion.getWorkflowId(), suggestion.getWorkspaceId());
        if (workflow == null) {
            throw new IllegalArgumentException("workflow not found: workflowId="
                    + suggestion.getWorkflowId() + ", workspaceId=" + suggestion.getWorkspaceId());
        }
        if (workflow.getLatestRevisionId() == null) {
            throw new IllegalStateException("workflow has no published revision: workflowId="
                    + suggestion.getWorkflowId());
        }
        WorkflowRevisionEntity revision = revisions.selectById(workflow.getLatestRevisionId());
        if (revision == null || revision.getGraphJson() == null) {
            throw new IllegalStateException("workflow revision not found: revisionId="
                    + workflow.getLatestRevisionId());
        }
        return revision.getGraphJson();
    }

    private String patchGraph(String baseGraph, SuggestionType type, JsonNode target,
                              JsonNode payload, RunSuggestionEntity suggestion) {
        ObjectNode root = readObject(baseGraph, "workflow revision graph");
        JsonNode steps = root.get("steps");
        if (steps == null || !steps.isArray()) {
            throw new IllegalStateException("workflow graph has no steps: workflowId="
                    + suggestion.getWorkflowId());
        }
        String nodeName = target.path("nodeName").asText(null);
        for (JsonNode step : (ArrayNode) steps) {
            if (nodeName == null || !nodeName.equals(step.path("name").asText())) {
                continue;
            }
            ObjectNode node = (ObjectNode) step;
            if (type == SuggestionType.NODE_POLICY_UPDATE) {
                int delta = payload.path("maxAttemptsDelta").asInt(1);
                int current = Math.max(1, node.path("maxAttempts").asInt(1));
                node.put("maxAttempts", current + delta);
                return root.toString();
            }
            String append = payload.path("append").asText(null);
            if (append == null || append.isEmpty()) {
                throw new IllegalArgumentException("suggestion payload missing prompt append: suggestionId="
                        + suggestion.getId());
            }
            node.put("promptTemplate", node.path("promptTemplate").asText("") + append);
            return root.toString();
        }
        throw new IllegalArgumentException("workflow step not found: nodeName=" + nodeName
                + ", workflowId=" + suggestion.getWorkflowId());
    }

    private ObjectNode findStep(String baseGraph, String nodeName, RunSuggestionEntity suggestion) {
        ObjectNode root = readObject(baseGraph, "workflow revision graph");
        JsonNode steps = root.get("steps");
        if (steps != null && steps.isArray()) {
            for (JsonNode step : steps) {
                if (nodeName != null && nodeName.equals(step.path("name").asText())) {
                    return (ObjectNode) step;
                }
            }
        }
        throw new IllegalArgumentException("workflow step not found: nodeName=" + nodeName
                + ", workflowId=" + suggestion.getWorkflowId());
    }

    private RunSuggestionEntity load(long workspaceId, long suggestionId) {
        RunSuggestionEntity suggestion = suggestions.selectById(suggestionId);
        if (suggestion == null || suggestion.getWorkspaceId() == null
                || suggestion.getWorkspaceId() != workspaceId) {
            throw new IllegalArgumentException("suggestion not found: suggestionId=" + suggestionId
                    + ", workspaceId=" + workspaceId);
        }
        return suggestion;
    }

    private SuggestionType typeOf(RunSuggestionEntity suggestion) {
        try {
            return SuggestionType.valueOf(suggestion.getType());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException("unknown suggestion type: type="
                    + suggestion.getType() + ", suggestionId=" + suggestion.getId());
        }
    }

    private void markApplied(RunSuggestionEntity suggestion, Long actorId, Long revisionId) {
        suggestion.setStatus("applied");
        suggestion.setAppliedBy(actorId);
        suggestion.setAppliedAt(Instant.now());
        if (revisionId != null) {
            suggestion.setAppliedRevisionId(revisionId);
        }
        suggestions.updateById(suggestion);
    }

    private void markRolledBack(RunSuggestionEntity suggestion, Long actorId, Long revisionId) {
        suggestion.setStatus("rolled_back");
        suggestion.setAppliedBy(actorId);
        suggestion.setAppliedAt(Instant.now());
        if (revisionId != null) {
            suggestion.setAppliedRevisionId(revisionId);
        }
        suggestions.updateById(suggestion);
    }

    private void audit(String action, RunSuggestionEntity suggestion, Long revisionId, Long actorId) {
        ObjectNode detail = mapper.createObjectNode();
        detail.put("suggestionId", suggestion.getId());
        detail.put("workflowId", suggestion.getWorkflowId());
        detail.put("runId", suggestion.getRunId());
        detail.put("type", suggestion.getType());
        if (revisionId != null) detail.put("revisionId", revisionId);
        if (actorId != null) detail.put("appliedBy", actorId);
        audit.record(action, "workflow_suggestion", String.valueOf(suggestion.getId()),
                "Workflow suggestion", detail.toString(), suggestion.getWorkspaceId());
    }

    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("invalid suggestion payload: " + e.getOriginalMessage(), e);
        }
    }

    private ObjectNode readObject(String json, String what) {
        JsonNode node = parse(json);
        if (!node.isObject()) {
            throw new IllegalStateException(what + " is not a JSON object");
        }
        return (ObjectNode) node;
    }
}
