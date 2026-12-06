package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.springframework.stereotype.Component;

@Component
public class SopWorkflowAdapter implements DagNodeAdapter {
    private final SopWorkflowPort port;

    public SopWorkflowAdapter(SopWorkflowPort port) {
        this.port = port;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.SOP;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        StepMode.Sop sop = (StepMode.Sop) step.mode();
        try {
            return NodeOutputCodec.toStepResult(port.execute(sop.sopCode(), context.workspaceId(), context.inputs(), context), null);
        } catch (RuntimeException e) {
            return StepResult.failed("SOP node " + step.name() + " failed for sop=" + sop.sopCode()
                    + ", workspaceId=" + context.workspaceId() + ": " + e.getMessage());
        }
    }
}
