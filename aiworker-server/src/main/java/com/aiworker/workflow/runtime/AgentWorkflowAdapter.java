package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AgentWorkflowAdapter implements DagNodeAdapter {

    private final AgentNodeInvoker invoker;

    @Autowired
    public AgentWorkflowAdapter(StepAdapterRegistry stepAdapters) {
        this((step, context) -> {
            WorkflowStep sequential = new WorkflowStep(
                    step.name(), step.agentName(), step.agentId(), step.promptTemplate(), new StepMode.Sequential(),
                    step.timeoutSecs(), step.errorMode(), step.outputVar(), step.outputContentType(),
                    step.rejectTo(), step.maxAttempts(), step.maxReworks(), step.artifactContract(),
                    step.nodeKind(), step.reworkPolicy());
            return stepAdapters.get(new StepMode.Sequential().typeName()).execute(sequential, context);
        });
    }

    AgentWorkflowAdapter(AgentNodeInvoker invoker) {
        this.invoker = invoker;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.AGENT;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        return invoker.execute(step, context);
    }
}
