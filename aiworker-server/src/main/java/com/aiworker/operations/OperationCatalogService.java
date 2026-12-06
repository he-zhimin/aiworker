package com.aiworker.operations;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.exception.aiworkerException;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OperationCatalogService {

    private final Map<String, OperationHandler> handlers;
    private final OperationPermissionGate gate;
    private final AuditEventService audit;
    private final OperationAuditTrail trail;

    public OperationCatalogService(List<OperationHandler> handlers,
                                   OperationPermissionGate gate,
                                   AuditEventService audit,
                                   OperationAuditTrail trail) {
        Map<String, OperationHandler> byId = new LinkedHashMap<>();
        for (OperationHandler handler : handlers) {
            String id = handler.definition().id();
            if (byId.putIfAbsent(id, handler) != null) {
                throw new IllegalStateException("duplicate operation id: " + id);
            }
        }
        this.handlers = byId;
        this.gate = gate;
        this.audit = audit;
        this.trail = trail;
    }

    public List<OperationDefinition> definitions() {
        return handlers.values().stream()
                .map(OperationHandler::definition)
                .sorted(Comparator.comparing(OperationDefinition::id))
                .toList();
    }

    public Object invoke(OperationCaller caller, String operationId, Map<String, Object> arguments) {
        if (caller == null || !caller.authenticated()) {
            throw new aiworkerException(401, "operation unauthorized: operationId="
                    + operationId + ", reason=authentication required");
        }
        OperationHandler handler = handlers.get(operationId);
        if (handler == null) {
            record(caller, operationId, operationId, arguments, "error",
                    "operation not found: operationId=" + operationId);
            throw new aiworkerException(404, "operation not found: operationId=" + operationId);
        }
        OperationDefinition definition = handler.definition();
        try {
            gate.check(caller, definition);
            Object result = handler.invoke(caller, arguments == null ? Map.of() : arguments);
            record(caller, operationId, definition.title(), arguments, "ok", null);
            return result;
        } catch (RuntimeException e) {
            record(caller, operationId, definition.title(), arguments, "error", e.getMessage());
            if (e instanceof aiworkerException known) {
                throw known;
            }
            throw new aiworkerException(500, "operation failed: operationId=" + operationId
                    + ", error=" + e.getMessage());
        }
    }

    private void record(OperationCaller caller, String operationId, String title,
                        Map<String, Object> arguments, String result, String error) {
        audit.record("operation.invoke", "operation", operationId, title,
                trail.detail(caller, operationId, arguments, result, error), caller.workspaceId());
    }
}
