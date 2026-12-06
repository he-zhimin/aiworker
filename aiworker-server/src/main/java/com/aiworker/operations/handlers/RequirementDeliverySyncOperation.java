package com.aiworker.operations.handlers;

import com.aiworker.operations.OperationArgs;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationDefinition;
import com.aiworker.operations.OperationHandler;
import com.aiworker.operations.OperationSchemas;
import com.aiworker.requirement.RequirementDeliveryService;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class RequirementDeliverySyncOperation implements OperationHandler {

    private final RequirementDeliveryService deliveries;

    public RequirementDeliverySyncOperation(RequirementDeliveryService deliveries) {
        this.deliveries = deliveries;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("requirement.delivery.sync", "Sync requirement deliveries",
                "Refresh PR/MR states and complete the requirement when every delivery merged.",
                "member", true,
                OperationSchemas.object(Map.of("requirementId", OperationSchemas.integer("Requirement id")),
                        List.of("requirementId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long requirementId = OperationArgs.requiredLong(arguments, "requirementId", definition().id());
        return deliveries.sync(caller.workspaceId(), requirementId);
    }
}
