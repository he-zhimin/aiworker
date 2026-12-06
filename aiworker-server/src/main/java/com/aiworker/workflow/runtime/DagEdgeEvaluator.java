package com.aiworker.workflow.runtime;

import com.aiworker.workflow.compiler.PebbleSubsetEvaluator;
import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.WorkflowEdge;

import java.util.Map;

public class DagEdgeEvaluator {

    private final PebbleSubsetEvaluator pebble = new PebbleSubsetEvaluator();

    public boolean matches(WorkflowEdge edge, Map<String, Object> outputs) {
        if (edge.kind() == EdgeKind.SUCCESS) {
            return true;
        }
        if (edge.kind() == EdgeKind.FAILURE) {
            return false;
        }
        try {
            String rendered = pebble.evaluateAsString(pebble.parseExpression(edge.expression()),
                    Map.of("outputs", outputs)).trim();
            if ("true".equalsIgnoreCase(rendered)) {
                return true;
            }
            if ("false".equalsIgnoreCase(rendered)) {
                return false;
            }
            throw new IllegalStateException("conditional edge must render true or false");
        } catch (RuntimeException e) {
            throw new IllegalStateException("conditional edge evaluation failed: " + edge, e);
        }
    }
}
