package com.aiworker.codeproject.api;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.common.result.R;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 代码项目档案管理：业务域下的仓库/工具链/PR 平台配置。
 * <p>
 * 项目归属业务域，业务域归属 workspace；跨 workspace 的 id 一律返回
 * not-found，避免通过项目/域 id 探测其他租户的配置。
 */
@RestController
@RequestMapping("/api/v1/code-projects")
@RequiredArgsConstructor
public class CodeProjectController {

    private final CodeProjectService codeProjectService;

    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<CodeProjectEntity>> list(@RequestParam Long businessDomainId,
                                           @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireDomainInWorkspace(businessDomainId, workspace(workspaceId));
        return R.ok(codeProjectService.listByDomain(businessDomainId));
    }

    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<CodeProjectEntity> get(@PathVariable Long id,
                                    @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(codeProjectService.requireInWorkspace(id, workspace(workspaceId)));
    }

    @PostMapping
    @RequireWorkspaceRole("member")
    public R<CodeProjectEntity> create(@RequestBody CodeProjectEntity project,
                                       @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireDomainInWorkspace(project.getBusinessDomainId(), workspace(workspaceId));
        return R.ok(codeProjectService.create(project));
    }

    @PutMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<CodeProjectEntity> update(@PathVariable Long id, @RequestBody CodeProjectEntity patch,
                                       @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        codeProjectService.requireInWorkspace(id, ws);
        if (patch.getBusinessDomainId() != null) {
            codeProjectService.requireDomainInWorkspace(patch.getBusinessDomainId(), ws);
        }
        return R.ok(codeProjectService.update(id, patch));
    }

    @DeleteMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<Void> delete(@PathVariable Long id,
                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireInWorkspace(id, workspace(workspaceId));
        codeProjectService.softDelete(id);
        return R.ok(null);
    }

    private static long workspace(Long headerWorkspaceId) {
        return WorkspaceDefaults.orDefault(headerWorkspaceId);
    }
}
