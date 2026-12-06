package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.WorkflowStep;

public interface DagNodeAdapter {
    NodeKind nodeKind();
    StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution);
}
