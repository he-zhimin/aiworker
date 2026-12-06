package com.aiworker.operations;

import java.util.Map;

public interface OperationHandler {

    OperationDefinition definition();

    Object invoke(OperationCaller caller, Map<String, Object> arguments);
}
