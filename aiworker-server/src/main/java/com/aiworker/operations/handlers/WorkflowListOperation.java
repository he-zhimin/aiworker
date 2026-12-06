package com.aiworker.operations.handlers;

import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationDefinition;
import com.aiworker.operations.OperationHandler;
import com.aiworker.operations.OperationSchemas;
import com.aiworker.workflow.service.WorkflowService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class WorkflowListOperation implements OperationHandler {

    private final WorkflowService workflows;

    public WorkflowListOperation(WorkflowService workflows) {
        this.workflows = workflows;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("workflow.list", "List workflows",
                "List workflows in the caller's workspace.", "admin", false,
                OperationSchemas.object(Map.of(), List.of()));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        return workflows.listByWorkspace(caller.workspaceId());
    }
}
