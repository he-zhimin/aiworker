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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SuggestionApplyServiceTest {

    private static final String GRAPH = "{\"schemaVersion\":\"2.0\",\"steps\":["
            + "{\"name\":\"build\",\"agentId\":11,\"agentName\":\"builder\",\"maxAttempts\":2,"
            + "\"promptTemplate\":\"build it\"},"
            + "{\"name\":\"review\",\"agentId\":12,\"agentName\":\"reviewer\",\"maxAttempts\":1,"
            + "\"promptTemplate\":\"review it\"}]}";

    @Mock RunSuggestionMapper suggestions;
    @Mock WorkflowService workflows;
    @Mock WorkflowRevisionMapper revisions;
    @Mock AgentQualityGateMapper gates;
    @Mock AgentQualityGateService gateService;
    @Mock AuditEventService audit;

    private final ObjectMapper mapper = new ObjectMapper();

    private SuggestionApplyService service() {
        return new SuggestionApplyService(suggestions, workflows, revisions, gates, gateService,
                mapper, audit);
    }

    @Test
    void nodePolicyApplyPublishesPatchedRevision() {
        RunSuggestionEntity suggestion = suggestion("NODE_POLICY_UPDATE",
                "{\"nodeName\":\"build\"}",
                "{\"maxAttemptsDelta\":2,\"evidence\":{\"runId\":42}}");
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        stubWorkflowAndRevision();
        when(workflows.publishGraph(eq(3L), eq(7L), eq(9L), anyString(), anyString()))
                .thenReturn(outcome(200L, 3));

        RunSuggestionEntity applied = service().apply(7L, 5L, 9L);

        ArgumentCaptor<String> graph = ArgumentCaptor.forClass(String.class);
        verify(workflows).publishGraph(eq(3L), eq(7L), eq(9L), graph.capture(), anyString());
        JsonNode patched = parse(graph.getValue());
        assertEquals(4, patched.get("steps").get(0).get("maxAttempts").asInt());
        assertEquals(1, patched.get("steps").get(1).get("maxAttempts").asInt());
        assertEquals("build it", patched.get("steps").get(0).get("promptTemplate").asText());

        assertEquals("applied", applied.getStatus());
        assertEquals(200L, applied.getAppliedRevisionId());
        assertEquals(9L, applied.getAppliedBy());
        assertNotNull(applied.getAppliedAt());
        ArgumentCaptor<RunSuggestionEntity> updated = ArgumentCaptor.forClass(RunSuggestionEntity.class);
        verify(suggestions).updateById(updated.capture());
        JsonNode storedPayload = parse(updated.getValue().getPayloadJson());
        assertEquals(GRAPH, storedPayload.get("preImageGraph").asText());
        verify(audit).record(eq("workflow.suggestion.applied"), eq("workflow_suggestion"),
                eq("5"), anyString(), anyString(), eq(7L));
    }

    @Test
    void promptAppendApplyExtendsPromptTemplate() {
        RunSuggestionEntity suggestion = suggestion("ROLE_PROMPT_APPEND",
                "{\"nodeName\":\"review\"}",
                "{\"append\":\"\\nAlways list blocking issues.\"}");
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        stubWorkflowAndRevision();
        when(workflows.publishGraph(eq(3L), eq(7L), eq(9L), anyString(), anyString()))
                .thenReturn(outcome(200L, 3));

        service().apply(7L, 5L, 9L);

        ArgumentCaptor<String> graph = ArgumentCaptor.forClass(String.class);
        verify(workflows).publishGraph(eq(3L), eq(7L), eq(9L), graph.capture(), anyString());
        String prompt = parse(graph.getValue()).get("steps").get(1).get("promptTemplate").asText();
        assertEquals("review it\nAlways list blocking issues.", prompt);
    }

    @Test
    void rollbackRestoresPreImageGraph() throws Exception {
        com.fasterxml.jackson.databind.node.ObjectNode applied = mapper.createObjectNode();
        applied.set("patch", parse("{\"maxAttemptsDelta\":2}"));
        applied.put("preImageGraph", GRAPH);
        String appliedPayload = mapper.writeValueAsString(applied);
        RunSuggestionEntity suggestion = suggestion("NODE_POLICY_UPDATE",
                "{\"nodeName\":\"build\"}", appliedPayload);
        suggestion.setStatus("applied");
        suggestion.setAppliedRevisionId(200L);
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        when(workflows.publishGraph(eq(3L), eq(7L), eq(9L), anyString(), anyString()))
                .thenReturn(outcome(201L, 4));

        RunSuggestionEntity rolledBack = service().rollback(7L, 5L, 9L);

        ArgumentCaptor<String> graph = ArgumentCaptor.forClass(String.class);
        verify(workflows).publishGraph(eq(3L), eq(7L), eq(9L), graph.capture(), anyString());
        assertEquals(GRAPH, graph.getValue());
        assertEquals("rolled_back", rolledBack.getStatus());
        assertEquals(201L, rolledBack.getAppliedRevisionId());
        verify(audit).record(eq("workflow.suggestion.rolled_back"), eq("workflow_suggestion"),
                eq("5"), anyString(), anyString(), eq(7L));
    }

    @Test
    void gateAddCreatesEnabledGateForNodeAgent() {
        RunSuggestionEntity suggestion = suggestion("GATE_ADD",
                "{\"nodeName\":\"build\"}",
                "{\"name\":\"before_publish_delivery_gate\",\"mode\":\"command\","
                        + "\"stage\":\"before_publish\",\"onFailure\":\"warn\","
                        + "\"executionScope\":\"run\",\"commandText\":\"git status --porcelain\","
                        + "\"timeoutSecs\":60}");
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        stubWorkflowAndRevision();
        AgentQualityGateEntity created = new AgentQualityGateEntity();
        created.setId(77L);
        when(gateService.create(eq(11L), eq(7L), any())).thenReturn(created);

        RunSuggestionEntity applied = service().apply(7L, 5L, 9L);

        ArgumentCaptor<AgentQualityGateService.GateDefinition> definition =
                ArgumentCaptor.forClass(AgentQualityGateService.GateDefinition.class);
        verify(gateService).create(eq(11L), eq(7L), definition.capture());
        assertEquals("before_publish_delivery_gate", definition.getValue().name());
        assertEquals("command", definition.getValue().mode());
        assertEquals("before_publish", definition.getValue().stage());
        verify(workflows, never()).publishGraph(anyLong(), anyLong(), any(),
                anyString(), anyString());

        assertEquals("applied", applied.getStatus());
        JsonNode storedPayload = parse(applied.getPayloadJson());
        assertEquals(77L, storedPayload.get("createdGateId").asLong());
        verify(audit).record(eq("workflow.suggestion.applied"), eq("workflow_suggestion"),
                eq("5"), anyString(), anyString(), eq(7L));
    }

    @Test
    void gateAddRollbackDisablesCreatedGate() {
        RunSuggestionEntity suggestion = suggestion("GATE_ADD",
                "{\"nodeName\":\"build\"}", "{\"createdGateId\":77}");
        suggestion.setStatus("applied");
        AgentQualityGateEntity gate = gate(77L, true);
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        when(gates.selectById(77L)).thenReturn(gate);

        RunSuggestionEntity rolledBack = service().rollback(7L, 5L, 9L);

        ArgumentCaptor<AgentQualityGateEntity> updated = ArgumentCaptor.forClass(AgentQualityGateEntity.class);
        verify(gates).updateById(updated.capture());
        assertEquals(false, updated.getValue().getEnabled());
        assertEquals("rolled_back", rolledBack.getStatus());
        verify(workflows, never()).publishGraph(anyLong(), anyLong(), any(),
                anyString(), anyString());
        verify(audit).record(eq("workflow.suggestion.rolled_back"), eq("workflow_suggestion"),
                eq("5"), anyString(), anyString(), eq(7L));
    }

    @Test
    void gateRemoveDisablesExistingGate() {
        RunSuggestionEntity suggestion = suggestion("GATE_REMOVE",
                "{\"gateId\":9,\"gateName\":\"slow_gate\",\"nodeName\":\"build\"}",
                "{\"gateId\":9}");
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        when(gateService.find(7L, 9L)).thenReturn(gate(9L, true));

        RunSuggestionEntity applied = service().apply(7L, 5L, 9L);

        ArgumentCaptor<AgentQualityGateEntity> updated = ArgumentCaptor.forClass(AgentQualityGateEntity.class);
        verify(gates).updateById(updated.capture());
        assertEquals(false, updated.getValue().getEnabled());
        assertEquals("applied", applied.getStatus());
        verify(workflows, never()).publishGraph(anyLong(), anyLong(), any(),
                anyString(), anyString());
    }

    @Test
    void gateRemoveRollbackReenablesGate() {
        RunSuggestionEntity suggestion = suggestion("GATE_REMOVE",
                "{\"gateId\":9,\"gateName\":\"slow_gate\"}", "{\"gateId\":9}");
        suggestion.setStatus("applied");
        when(suggestions.selectById(5L)).thenReturn(suggestion);
        when(gates.selectById(9L)).thenReturn(gate(9L, false));

        service().rollback(7L, 5L, 9L);

        ArgumentCaptor<AgentQualityGateEntity> updated = ArgumentCaptor.forClass(AgentQualityGateEntity.class);
        verify(gates).updateById(updated.capture());
        assertEquals(true, updated.getValue().getEnabled());
    }

    @Test
    void repeatedApplyDoesNotPublishAgain() {
        RunSuggestionEntity suggestion = suggestion("NODE_POLICY_UPDATE",
                "{\"nodeName\":\"build\"}", "{\"maxAttemptsDelta\":2}");
        suggestion.setStatus("applied");
        suggestion.setAppliedRevisionId(200L);
        when(suggestions.selectById(5L)).thenReturn(suggestion);

        RunSuggestionEntity applied = service().apply(7L, 5L, 9L);

        assertEquals(200L, applied.getAppliedRevisionId());
        verify(workflows, never()).publishGraph(anyLong(), anyLong(), any(),
                anyString(), anyString());
        verify(suggestions, never()).updateById(any(RunSuggestionEntity.class));
    }

    @Test
    void crossWorkspaceSuggestionIsNotFoundWithIds() {
        RunSuggestionEntity suggestion = suggestion("NODE_POLICY_UPDATE",
                "{\"nodeName\":\"build\"}", "{\"maxAttemptsDelta\":2}");
        suggestion.setWorkspaceId(99L);
        when(suggestions.selectById(5L)).thenReturn(suggestion);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service().apply(7L, 5L, 9L));

        assertTrue(error.getMessage().contains("suggestionId=5"));
        assertTrue(error.getMessage().contains("workspaceId=7"));
        verify(workflows, never()).publishGraph(anyLong(), anyLong(), any(),
                anyString(), anyString());
    }

    private void stubWorkflowAndRevision() {
        WorkflowEntity workflow = new WorkflowEntity();
        workflow.setId(3L);
        workflow.setWorkspaceId(7L);
        workflow.setLatestRevisionId(100L);
        when(workflows.get(3L, 7L)).thenReturn(workflow);
        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setId(100L);
        revision.setRevision(2);
        revision.setGraphJson(GRAPH);
        when(revisions.selectById(100L)).thenReturn(revision);
    }

    private WorkflowService.PublishOutcome outcome(long revisionId, int number) {
        WorkflowRevisionEntity revision = new WorkflowRevisionEntity();
        revision.setId(revisionId);
        revision.setRevision(number);
        WorkflowEntity workflow = new WorkflowEntity();
        workflow.setId(3L);
        workflow.setLatestRevisionId(revisionId);
        return new WorkflowService.PublishOutcome(workflow, revision);
    }

    private RunSuggestionEntity suggestion(String type, String targetJson, String payloadJson) {
        RunSuggestionEntity row = new RunSuggestionEntity();
        row.setId(5L);
        row.setEvaluationId(4L);
        row.setWorkspaceId(7L);
        row.setWorkflowId(3L);
        row.setRunId(42L);
        row.setType(type);
        row.setTargetJson(targetJson);
        row.setPayloadJson(payloadJson);
        row.setStatus("proposed");
        return row;
    }

    private AgentQualityGateEntity gate(long id, boolean enabled) {
        AgentQualityGateEntity gate = new AgentQualityGateEntity();
        gate.setId(id);
        gate.setAgentId(11L);
        gate.setWorkspaceId(7L);
        gate.setEnabled(enabled);
        return gate;
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
