package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TeamWorkflowAdapterTest {

    private final PayloadStore payloads = mock(PayloadStore.class);
    private final TeamWorkflowPort port = mock(TeamWorkflowPort.class);
    private final TeamWorkflowAdapter adapter = new TeamWorkflowAdapter(port, payloads);

    @Test
    void teamResultIsPersistedAsPayload() {
        when(port.run(eq(7L), eq(99L), eq("build"), eq("11"), anyInt(), any()))
                .thenReturn(new TeamNodeResult("aggregated", Map.of("taskCount", 2)));
        when(payloads.storeString(99L, "aggregated", "text/plain")).thenReturn("mwf://99/team-payload");

        StepResult result = adapter.execute(step(), context(), execution());

        assertEquals(StepResult.State.SUCCEEDED, result.state());
        assertEquals("mwf://99/team-payload", result.outputPayloadUri());
        assertEquals("aggregated", result.outputValue());
        verify(payloads).storeString(99L, "aggregated", "text/plain");
    }

    @Test
    void teamFailureDoesNotStorePayload() {
        when(port.run(anyLong(), anyLong(), anyString(), anyString(), anyInt(), any()))
                .thenThrow(new IllegalStateException("team node timed out: teamId=7"));

        StepResult result = adapter.execute(step(), context(), execution());

        assertEquals(StepResult.State.FAILED, result.state());
        assertTrue(result.errorMessage().contains("teamId=7"));
        verifyNoInteractions(payloads);
    }

    private WorkflowStep step() {
        return new WorkflowStep("team-node", null, null, "build", new StepMode.Team(7L), 30,
                null, "result", "text", null, 1, 0, null, NodeKind.TEAM, null);
    }

    private WorkflowRunContext context() {
        return new WorkflowRunContext(11L, 99L, 2L, 3L, Map.of());
    }

    private DagExecution execution() {
        return new DagExecution(new WorkflowLease(11L, 99L, "owner", 1,
                Instant.parse("2026-12-02T00:00:30Z")), 1, 0, "key", "team-node");
    }
}
