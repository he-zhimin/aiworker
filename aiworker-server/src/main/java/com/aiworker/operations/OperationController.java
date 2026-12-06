package com.aiworker.operations;

import com.aiworker.common.result.R;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Tag(name = "公共操作目录")
@RestController
@RequestMapping("/api/v1/operations")
public class OperationController {

    private final OperationCatalogService catalog;
    private final OperationCallerResolver callers;

    public OperationController(OperationCatalogService catalog, OperationCallerResolver callers) {
        this.catalog = catalog;
        this.callers = callers;
    }

    @Operation(summary = "List the operations exposed over REST and MCP.")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<OperationDefinition>> list() {
        return R.ok(catalog.definitions());
    }

    @Operation(summary = "Invoke a catalog operation with the same permission and audit rules as MCP.")
    @PostMapping("/{operationId}/invoke")
    public R<Object> invoke(@PathVariable String operationId,
                            @RequestBody(required = false) InvokeBody body) {
        Map<String, Object> arguments = body == null || body.arguments() == null
                ? Map.of() : body.arguments();
        return R.ok(catalog.invoke(callers.fromCurrentRequest(), operationId, arguments));
    }

    public record InvokeBody(Map<String, Object> arguments) {
    }
}
