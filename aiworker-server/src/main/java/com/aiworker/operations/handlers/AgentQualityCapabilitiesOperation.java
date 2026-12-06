package com.aiworker.operations.handlers;

import com.aiworker.agent.quality.AgentCapabilityCatalogService;
import com.aiworker.operations.OperationArgs;
import com.aiworker.operations.OperationCaller;
import com.aiworker.operations.OperationDefinition;
import com.aiworker.operations.OperationHandler;
import com.aiworker.operations.OperationSchemas;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class AgentQualityCapabilitiesOperation implements OperationHandler {

    private final AgentCapabilityCatalogService catalog;

    public AgentQualityCapabilitiesOperation(AgentCapabilityCatalogService catalog) {
        this.catalog = catalog;
    }

    @Override
    public OperationDefinition definition() {
        return new OperationDefinition("agent.quality_capabilities", "Describe agent capabilities",
                "Describe an agent's verification capabilities.", "viewer", false,
                OperationSchemas.object(Map.of("agentId", OperationSchemas.integer("Agent id")),
                        List.of("agentId")));
    }

    @Override
    public Object invoke(OperationCaller caller, Map<String, Object> arguments) {
        long agentId = OperationArgs.requiredLong(arguments, "agentId", definition().id());
        return catalog.catalog(agentId, caller.workspaceId());
    }
}
