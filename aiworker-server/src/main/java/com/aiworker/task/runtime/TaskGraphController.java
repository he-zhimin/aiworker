package com.aiworker.task.runtime;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.common.result.R;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;

import java.util.List;

/**
 * Read-only unified task-graph API.
 *
 * <p>Exposes plan runs and team boards through one shape
 * ({@link TaskGraphView}) so clients do not need to know which taxonomy backs a
 * given task graph. Read-only: mutations keep flowing through the owning
 * services (plan executor / team task service) which enforce their own
 * transition, lease and approval rules.
 */
@Tag(name = "统一任务图")
@RestController
@RequestMapping("/api/v1/task-graph")
@RequiredArgsConstructor
public class TaskGraphController {

    private final TaskRuntimeRegistry registry;

    @Operation(summary = "支持的来源类型")
    @GetMapping("/sources")
    @RequireWorkspaceRole("viewer")
    public R<List<String>> sources() {
        return R.ok(registry.supportedSources());
    }

    @Operation(summary = "按来源读取统一任务图")
    @GetMapping("/{sourceType}/{ownerId}")
    @RequireWorkspaceRole("viewer")
    public R<TaskGraphView> graph(@PathVariable String sourceType,
                                  @PathVariable Long ownerId) {
        return R.ok(registry.snapshot(sourceType, ownerId));
    }
}