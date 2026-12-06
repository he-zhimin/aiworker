package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.PebbleSubsetEvaluator;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class TeamWorkflowAdapter implements DagNodeAdapter {

    private final TeamWorkflowPort port;
    private final PayloadStore payloads;
    private final PebbleSubsetEvaluator pebble = new PebbleSubsetEvaluator();

    @Autowired
    public TeamWorkflowAdapter(TeamWorkflowPort port, PayloadStore payloads) {
        this.port = port;
        this.payloads = payloads;
    }

    @Override
    public NodeKind nodeKind() {
        return NodeKind.TEAM;
    }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context, DagExecution execution) {
        if (!(step.mode() instanceof StepMode.Team teamMode)) {
            return StepResult.failed("team node requires team mode");
        }
        try {
            String prompt = pebble.evaluateAsString(pebble.parseTemplate(step.promptTemplate()), context.templateContext());
            TeamNodeResult result = port.run(teamMode.teamId(), context.workspaceId(), prompt,
                    Long.toString(context.runId()), timeout(step), execution);
            String payloadUri = payloads.storeString(context.workspaceId(), result.content(), "text/plain");
            return StepResult.succeeded(payloadUri, "text", result.content(), "team completed");
        } catch (RuntimeException e) {
            return StepResult.failed("team node failed: " + e.getMessage());
        }
    }

    private int timeout(WorkflowStep step) {
        return step.timeoutSecs() == null || step.timeoutSecs() <= 0 ? 300 : step.timeoutSecs();
    }
}
