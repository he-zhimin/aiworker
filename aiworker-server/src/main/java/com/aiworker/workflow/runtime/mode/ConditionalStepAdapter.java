package com.aiworker.workflow.runtime.mode;

import org.springframework.stereotype.Component;
import com.aiworker.workflow.compiler.PebbleSubsetEvaluator;
import com.aiworker.workflow.compiler.ir.StepMode;
import com.aiworker.workflow.compiler.ir.WorkflowStep;
import com.aiworker.workflow.runtime.AgentStepExecutor;
import com.aiworker.workflow.runtime.StepAdapter;
import com.aiworker.workflow.runtime.StepResult;
import com.aiworker.workflow.runtime.WorkflowRunContext;

/**
 * {@code conditional} — runs the embedded agent step only when the configured
 * Pebble expression evaluates true against the current run context. A false
 * verdict yields {@link StepResult.State#SKIPPED}; an evaluation error fails
 * the step. Skipped steps still emit a run-step row so the history captures
 * the routing decision.
 */
@Component
public class ConditionalStepAdapter implements StepAdapter {

    private final PebbleSubsetEvaluator pebble;
    private final AgentStepExecutor executor;

    public ConditionalStepAdapter(PebbleSubsetEvaluator pebble, AgentStepExecutor executor) {
        this.pebble = pebble;
        this.executor = executor;
    }

    @Override
    public String typeName() { return "conditional"; }

    @Override
    public StepResult execute(WorkflowStep step, WorkflowRunContext context) {
        if (!(step.mode() instanceof StepMode.Conditional cond)) {
            return StepResult.failed("conditional adapter received non-conditional mode: "
                    + step.mode().typeName());
        }

        boolean truth;
        try {
            var compiled = pebble.parseExpression(cond.expression());
            truth = pebble.evaluateAsBoolean(compiled, context.templateContext());
        } catch (Exception e) {
            return StepResult.failed("conditional expression evaluation failed for step '"
                    + step.name() + "': " + e.getMessage());
        }

        if (!truth) {
            return StepResult.skipped("guard expression evaluated false");
        }

        return executor.run(step, context);
    }
}
