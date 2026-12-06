package com.aiworker.workflow.runtime;

import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class DefaultSopWorkflowPort implements SopWorkflowPort {
    @Override
    public NodeOutput execute(String sopCode, long workspaceId, Map<String, Object> inputs, WorkflowRunContext context) {
        throw new IllegalStateException("SOP execution is not configured for sop=" + sopCode + ", workspaceId=" + workspaceId);
    }
}
