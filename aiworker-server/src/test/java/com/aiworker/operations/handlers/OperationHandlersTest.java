package com.aiworker.operations.handlers;

import com.aiworker.agent.quality.AgentCapabilityCatalogService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;
import com.aiworker.requirement.RequirementDeliveryService;
import com.aiworker.requirement.RequirementService;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import com.aiworker.workflow.service.WorkflowService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationHandlersTest {

    private final OperationCaller caller = new OperationCaller(9L, 42L, "alice", "user", "rest", null);

    @Test
    void workflowListDelegatesWithWorkspace() {
        WorkflowService service = mock(WorkflowService.class);
        when(service.listByWorkspace(9L)).thenReturn(List.of());
        assertEquals(List.of(), new WorkflowListOperation(service).invoke(caller, Map.of()));
    }

    @Test
    void workflowArtifactsRejectsForeignRunWithNotFound() {
        WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(5L);
        run.setWorkspaceId(99L);
        when(runs.selectById(5L)).thenReturn(run);
        RunArtifactService artifacts = mock(RunArtifactService.class);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new WorkflowRunArtifactsListOperation(runs, artifacts)
                        .invoke(caller, Map.of("runId", 5)));
        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("runId=5"));
        assertTrue(e.getMessage().contains("workspaceId=9"));
        verifyNoInteractions(artifacts);
    }

    @Test
    void workflowArtifactsReturnsManifestForOwnRun() {
        WorkflowRunMapper runs = mock(WorkflowRunMapper.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(5L);
        run.setWorkspaceId(9L);
        when(runs.selectById(5L)).thenReturn(run);
        RunArtifactService artifacts = mock(RunArtifactService.class);
        when(artifacts.list(5L, 9L)).thenReturn(List.of());
        assertEquals(List.of(), new WorkflowRunArtifactsListOperation(runs, artifacts)
                .invoke(caller, Map.of("runId", "5")));
    }

    @Test
    void agentCapabilitiesUsesRequestedWorkspace() {
        AgentCapabilityCatalogService catalog = mock(AgentCapabilityCatalogService.class);
        new AgentQualityCapabilitiesOperation(catalog).invoke(caller, Map.of("agentId", 3));
        verify(catalog).catalog(3L, 9L);
    }

    @Test
    void requirementsListPassesOptionalStatus() {
        RequirementService requirements = mock(RequirementService.class);
        new RequirementListOperation(requirements).invoke(caller, Map.of("status", "open"));
        verify(requirements).list(9L, "open");
    }

    @Test
    void deliverySyncRequiresRequirementId() {
        RequirementDeliveryService deliveries = mock(RequirementDeliveryService.class);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> new RequirementDeliverySyncOperation(deliveries).invoke(caller, Map.of()));
        assertTrue(e.getMessage().contains("operationId=requirement.delivery.sync"));
        assertTrue(e.getMessage().contains("argument=requirementId"));
    }
}
