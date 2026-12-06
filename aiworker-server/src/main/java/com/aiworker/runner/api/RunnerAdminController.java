package com.aiworker.runner.api;

import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.service.RunnerRegistryService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Admin surface for runner registration, listing and disable. The plaintext
 * token is only ever returned by {@code POST /api/v1/runners}; every later
 * read exposes the runner metadata without the hash.
 */
@Tag(name = "Runner 管理")
@RestController
@RequestMapping("/api/v1/runners")
@RequiredArgsConstructor
public class RunnerAdminController {

    private final RunnerRegistryService registry;
    private final AgentScopeGuard guard;

    public record RegisterBody(String name, String version, Integer protocolVersion, String capabilitiesJson) {
    }

    @Operation(summary = "Register a runner and return its one-time token.")
    @PostMapping
    @RequireWorkspaceRole("admin")
    public R<RunnerRegistryService.Registration> register(@RequestBody RegisterBody body,
                                                          @RequestHeader("X-Workspace-Id") long workspaceId) {
        Long actorId = guard.currentUser() == null ? null : guard.currentUser().getId();
        return R.ok(registry.register(workspaceId, actorId, body.name(), body.version(),
                body.protocolVersion(), body.capabilitiesJson()));
    }

    @Operation(summary = "List registered runners for the workspace.")
    @GetMapping
    @RequireWorkspaceRole("admin")
    public R<List<WorkflowRunnerEntity>> list(@RequestHeader("X-Workspace-Id") long workspaceId) {
        return R.ok(registry.list(workspaceId));
    }

    @Operation(summary = "Disable a runner; its token stops authenticating immediately.")
    @PostMapping("/{runnerId}/disable")
    @RequireWorkspaceRole("admin")
    public ResponseEntity<?> disable(@PathVariable long runnerId,
                                     @RequestHeader("X-Workspace-Id") long workspaceId) {
        try {
            registry.disable(workspaceId, runnerId);
            return ResponseEntity.ok(R.ok());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(404).body(R.fail(404, e.getMessage()));
        }
    }
}
