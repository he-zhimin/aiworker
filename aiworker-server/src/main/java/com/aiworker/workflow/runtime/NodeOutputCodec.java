package com.aiworker.workflow.runtime;

import java.util.List;
import java.util.Map;

public final class NodeOutputCodec {
    private NodeOutputCodec() {
    }

    public static NodeOutput from(StepResult result) {
        if (result.state() != StepResult.State.SUCCEEDED) {
            throw new IllegalArgumentException("only successful results have node output");
        }
        String type = result.outputContentType() == null ? "text" : result.outputContentType();
        validate(type, result.outputValue());
        return new NodeOutput(type, result.outputValue(), result.outputSummary());
    }

    public static StepResult toStepResult(NodeOutput output, String payloadUri) {
        validate(output.contentType(), output.value());
        return StepResult.succeeded(payloadUri, output.contentType(), output.value(), output.summary());
    }

    private static void validate(String type, Object value) {
        if ("text".equals(type) && (value == null || value instanceof String)) return;
        if ("json".equals(type) && (value == null || value instanceof Map<?, ?> || value instanceof List<?>)) return;
        throw new IllegalArgumentException("unsupported node output contentType=" + type + ", valueType="
                + (value == null ? "null" : value.getClass().getName()));
    }
}
