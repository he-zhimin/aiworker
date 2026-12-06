package com.aiworker.workflow.runtime;

@FunctionalInterface
public interface TeamWorkflowPort {
    TeamNodeResult run(long teamId, long workspaceId, String prompt, String parentRunId,
                       int timeoutSecs, DagExecution execution);
}
