package com.aiworker.operations.handlers;

import com.aiworker.operations.OperationArgs;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationDefinition;
import com.aiworker.operations.OperationHandler;
import com.aiworker.operations.OperationSchemas;
import com.aiworker.requirement.RequirementService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class RequirementListOperation implements OperationHandler {

    private final RequirementService requirements;

    public RequirementListOperation(RequirementService requirements) {
        this.requirements = requirements;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("requirement.list", "List requirements",
                "List requirements in the caller's workspace, optionally filtered by status.",
                "viewer", false,
                OperationSchemas.object(Map.of("status", OperationSchemas.string("Optional status filter")),
                        List.of()));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        return requirements.list(caller.workspaceId(),
                OperationArgs.optionalString(arguments, "status", definition().id()));
    }
}
