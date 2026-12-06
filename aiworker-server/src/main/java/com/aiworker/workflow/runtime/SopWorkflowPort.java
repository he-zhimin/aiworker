package com.aiworker.workflow.runtime;

import java.util.Map;

@FunctionalInterface
public interface SopWorkflowPort {
    NodeOutput execute(String sopCode, long workspaceId, Map<String, Object> inputs, WorkflowRunContext context);
}
