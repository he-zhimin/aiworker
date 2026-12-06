package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class ApprovalWorkflowAdapter implements DagNodeAdapter {
    private final StepAdapter legacyAdapter;

    @Autowired
    public ApprovalWorkflowAdapter(StepAdapterRegistry legacyAdapters) {
        this(legacyAdapters.get("await_approval"));
    }

    ApprovalWorkflowAdapter(StepAdapter legacyAdapter) {
        this.legacyAdapter = legacyAdapter;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.APPROVAL;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        StepMode.Approval approval = (StepMode.Approval) step.mode();
        WorkflowStep delegated = new WorkflowStep(step.name(), null, null, null,
                new StepMode.AwaitApproval(approval.approvalKind(), approval.approverChannels(),
                        approval.approvalMessage(), approval.timeoutSecs()),
                step.timeoutSecs(), step.errorMode(), step.outputVar(), step.outputContentType(),
                null, step.maxAttempts(), step.maxReworks(), step.artifactContract(), step.nodeKind(), step.reworkPolicy());
        return legacyAdapter.execute(delegated, context);
    }
}
