package com.aiworker.operations.handlers;

import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationArgs;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationDefinition;
import com.aiworker.operations.OperationHandler;
import com.aiworker.operations.OperationSchemas;
import com.aiworker.workflow.artifact.RunArtifactService;
import com.aiworker.workflow.model.WorkflowRunEntity;
import com.aiworker.workflow.repository.WorkflowRunMapper;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class WorkflowRunArtifactsListOperation implements OperationHandler {

    private final WorkflowRunMapper runs;
    private final RunArtifactService artifacts;

    public WorkflowRunArtifactsListOperation(WorkflowRunMapper runs, RunArtifactService artifacts) {
        this.runs = runs;
        this.artifacts = artifacts;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("workflow.run.artifacts.list", "List run artifacts",
                "List manifest rows captured for a workflow run.", "admin", false,
                OperationSchemas.object(Map.of("runId", OperationSchemas.integer("Workflow run id")),
                        List.of("runId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long runId = OperationArgs.requiredLong(arguments, "runId", definition().id());
        WorkflowRunEntity run = runs.selectById(runId);
        if (run == null || run.getWorkspaceId() == null || run.getWorkspaceId() != caller.workspaceId()) {
            throw new aiworkerException(404, "run not found: runId=" + runId
                    + ", workspaceId=" + caller.workspaceId());
        }
        return artifacts.list(runId, caller.workspaceId());
    }
}
