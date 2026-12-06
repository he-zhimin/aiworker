package com.aiworker.workflow.compiler.ir;

public record WorkflowEdge(String from, String to, EdgeKind kind, String expression) {
}
