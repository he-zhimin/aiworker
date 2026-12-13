package com.aiworker.codeproject.api;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.aiworker.codeproject.service.CodeProjectService;
import com.aiworker.common.result.R;
import com.aiworker.security.credentials.CredentialCipher;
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
 * not-found，避免通过项目/域 id 探测其他租户的配置。读接口只返回
 * {@link CodeProjectView}，凭证密文与明文均不出站。
 */
@RestController
@RequestMapping("/api/v1/code-projects")
@RequiredArgsConstructor
public class CodeProjectController {

    private final CodeProjectService codeProjectService;
    private final CredentialCipher cipher;

    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<CodeProjectView>> list(@RequestParam Long businessDomainId,
                                         @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireDomainInWorkspace(businessDomainId, workspace(workspaceId));
        return R.ok(codeProjectService.listByDomain(businessDomainId).stream().map(this::view).toList());
    }

    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<CodeProjectView> get(@PathVariable Long id,
                                  @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(view(codeProjectService.requireInWorkspace(id, workspace(workspaceId))));
    }

    @PostMapping
    @RequireWorkspaceRole("member")
    public R<CodeProjectView> create(@RequestBody CodeProjectEntity project,
                                     @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireDomainInWorkspace(project.getBusinessDomainId(), workspace(workspaceId));
        return R.ok(view(codeProjectService.create(project)));
    }

    @PutMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<CodeProjectView> update(@PathVariable Long id, @RequestBody CodeProjectEntity patch,
                                     @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = workspace(workspaceId);
        codeProjectService.requireInWorkspace(id, ws);
        if (patch.getBusinessDomainId() != null) {
            codeProjectService.requireDomainInWorkspace(patch.getBusinessDomainId(), ws);
        }
        return R.ok(view(codeProjectService.update(id, patch)));
    }

    @DeleteMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<Void> delete(@PathVariable Long id,
                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        codeProjectService.requireInWorkspace(id, workspace(workspaceId));
        codeProjectService.softDelete(id);
        return R.ok(null);
    }

    @PostMapping("/{id}/test-connection")
    @RequireWorkspaceRole("member")
    public R<GitConnectionResult> testConnection(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(codeProjectService.testConnection(id, workspace(workspaceId)));
    }

    private CodeProjectView view(CodeProjectEntity entity) {
        String token = cipher.decrypt(entity.getGitTokenCipher());
        return CodeProjectView.of(entity, token == null ? null : cipher.mask(token));
    }

    private static long workspace(Long headerWorkspaceId) {
        return WorkspaceDefaults.orDefault(headerWorkspaceId);
    }
}
