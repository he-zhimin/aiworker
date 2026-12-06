package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.WorkflowStep;

@FunctionalInterface
public interface AgentNodeInvoker {
    StepResult execute(WorkflowStep step, WorkflowRunContext context);
}
