package com.aiworker.operations;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationCatalogServiceTest {

    private final AuditEventService audit = mock(AuditEventService.class);
    private final OperationPermissionGate gate =
            new OperationPermissionGate(mock(WorkspaceService.class), false);

    @Test
    void duplicateOperationIdsFailFast() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new OperationCatalogService(List.of(
                        handler("requirement.list", args -> "a"),
                        handler("requirement.list", args -> "b")), gate, audit,
                        new OperationAuditTrail()));
        assertTrue(e.getMessage().contains("requirement.list"));
    }

    @Test
    void invokeReturnsHandlerResultAndAuditsSuccess() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> List.of("r1"))), gate, audit,
                new OperationAuditTrail());
        Object result = catalog.invoke(caller(), "requirement.list", Map.of("status", "open"));
        assertEquals(List.of("r1"), result);
        verify(audit).record(eq("operation.invoke"), eq("operation"), eq("requirement.list"),
                anyString(), contains("\"result\":\"ok\""), eq(9L));
    }

    @Test
    void unknownOperationIsNotFoundAndAudited() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> "ok")), gate, audit,
                new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "nope.nope", Map.of()));
        assertEquals(404, e.getCode());
        assertTrue(e.getMessage().contains("operationId=nope.nope"));
        verify(audit).record(anyString(), anyString(), eq("nope.nope"), anyString(),
                contains("\"result\":\"error\""), eq(9L));
    }

    @Test
    void permissionDenialIsAuditedThenRethrown() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handlerAdmin("workflow.list", args -> "ok")), gate, audit,
                new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "workflow.list", Map.of()));
        assertEquals(403, e.getCode());
        verify(audit).record(eq("operation.invoke"), eq("operation"), eq("workflow.list"),
                anyString(), contains("minRole=admin"), eq(9L));
    }

    @Test
    void unexpectedFailureIsWrappedWithOperationIdAndAudited() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("requirement.list", args -> {
                    throw new IllegalStateException("boom");
                })), gate, audit, new OperationAuditTrail());
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> catalog.invoke(caller(), "requirement.list", Map.of()));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
        assertTrue(e.getMessage().contains("boom"));
        verify(audit).record(anyString(), anyString(), eq("requirement.list"), anyString(),
                contains("\"result\":\"error\""), eq(9L));
    }

    @Test
    void definitionsAreSortedAndExposeSchema() {
        OperationCatalogService catalog = new OperationCatalogService(
                List.of(handler("b.op", args -> "b"), handler("a.op", args -> "a")), gate, audit,
                new OperationAuditTrail());
        assertEquals(List.of("a.op", "b.op"),
                catalog.definitions().stream().map(OperationDefinition::id).toList());
        assertEquals("object", catalog.definitions().get(0).inputSchema().get("type"));
    }

    private static OperationCaller caller() {
        return new OperationCaller(9L, 42L, "alice", "user", "rest", "127.0.0.1");
    }

    private static OperationHandler handler(String id,
                                            java.util.function.Function<Map<String, Object>, Object> fn) {
        return new OperationHandler() {
            public OperationDefinition definition() {
                return OperationPermissionGateTest.def(id, "viewer");
            }

            public Object invoke(OperationCaller caller, Map<String, Object> args) {
                return fn.apply(args);
            }
        };
    }

    private static OperationHandler handlerAdmin(String id,
                                                 java.util.function.Function<Map<String, Object>, Object> fn) {
        return new OperationHandler() {
            public OperationDefinition definition() {
                return OperationPermissionGateTest.def(id, "admin");
            }

            public Object invoke(OperationCaller caller, Map<String, Object> args) {
                return fn.apply(args);
            }
        };
    }
}
