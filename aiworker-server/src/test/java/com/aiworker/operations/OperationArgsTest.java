package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OperationArgsTest {

    @Test
    void requiredLongAcceptsNumberAndNumericString() {
        assertEquals(7L, OperationArgs.requiredLong(Map.of("id", 7), "id", "op"));
        assertEquals(8L, OperationArgs.requiredLong(Map.of("id", "8"), "id", "op"));
    }

    @Test
    void requiredLongReportsOperationIdAndArgument() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> OperationArgs.requiredLong(Map.of(), "runId", "workflow.run.artifacts.list"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("operationId=workflow.run.artifacts.list"));
        assertTrue(e.getMessage().contains("argument=runId"));
    }

    @Test
    void optionalStringRejectsObjectValues() {
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> OperationArgs.optionalString(Map.of("status", Map.of("a", 1)), "status", "requirement.list"));
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
        assertTrue(e.getMessage().contains("argument=status"));
    }
}
