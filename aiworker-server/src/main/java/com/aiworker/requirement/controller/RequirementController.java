package com.aiworker.requirement.controller;

import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.requirement.RequirementActor;
import com.aiworker.requirement.RequirementDeliveryService;
import com.aiworker.requirement.RequirementService;
import com.aiworker.requirement.model.RequirementDeliveryEntity;
import com.aiworker.requirement.model.RequirementEntity;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 需求与多仓库交付 API。工作区来自 {@code X-Workspace-Id}（缺省回落默认工作区）；
 * 读接口任意已登录成员可用，写接口要求需求 owner 或全局管理员。
 */
@Tag(name = "需求与交付")
@RestController
@RequestMapping("/api/v1/requirements")
@RequiredArgsConstructor
public class RequirementController {

    private final RequirementService requirements;
    private final RequirementDeliveryService deliveries;
    private final AgentScopeGuard guard;

    public record CreateBody(String title, String description, Long projectId,
                             Long conversationId, Long workflowId,
                             String baseBranch, String workBranch, String repositoryBranches) {
    }

    public record DeliveryBody(Long projectId, String sourceBranch, String targetBranch,
                               String title, String description, Long workflowRunId) {
    }

    public record IssueBody(String source, String externalId, String url,
                            String title, String description) {
    }

    public record ConversationBody(Long conversationId) {
    }

    @Operation(summary = "Create a requirement.")
    @PostMapping
    @RequireWorkspaceRole("member")
    public R<RequirementEntity> create(@RequestBody CreateBody body,
                                       @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        String source = body.conversationId() == null ? "manual" : "conversation";
        return R.ok(requirements.create(ws, actor.userId(),
                new RequirementService.RequirementDraft(body.title(), body.description(), body.projectId(),
                        source, body.conversationId(), body.workflowId(),
                        body.baseBranch(), body.workBranch(), body.repositoryBranches())));
    }

    @Operation(summary = "List requirements in the current workspace.")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<RequirementEntity>> list(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(requirements.list(WorkspaceDefaults.orDefault(workspaceId), status));
    }

    @Operation(summary = "Get one requirement.")
    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<RequirementEntity> get(@PathVariable Long id,
                                    @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(requirements.require(WorkspaceDefaults.orDefault(workspaceId), id));
    }

    @Operation(summary = "Import a GitHub/GitLab issue as a requirement (idempotent).")
    @PostMapping("/imports/github")
    @RequireWorkspaceRole("member")
    public R<RequirementEntity> importIssue(@RequestBody IssueBody body,
                                            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        return R.ok(requirements.importIssue(ws, new RequirementService.IssueImport(body.source(),
                body.externalId(), body.url(), body.title(), body.description(), actor.userId())));
    }

    @Operation(summary = "Link a conversation to a requirement (first link wins).")
    @PostMapping("/{id}/conversation")
    @RequireWorkspaceRole("member")
    public R<RequirementEntity> linkConversation(@PathVariable Long id,
                                                 @RequestBody ConversationBody body,
                                                 @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        requireManage(ws, id, actor);
        return R.ok(requirements.linkConversation(ws, id, body.conversationId()));
    }

    @Operation(summary = "Cancel a requirement.")
    @PostMapping("/{id}/cancel")
    @RequireWorkspaceRole("member")
    public R<RequirementEntity> cancel(@PathVariable Long id,
                                       @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        requireManage(ws, id, actor);
        return R.ok(requirements.cancel(ws, id, actor.userId(), actor.admin()));
    }

    @Operation(summary = "Open a PR/MR delivery for one repository.")
    @PostMapping("/{id}/deliveries")
    @RequireWorkspaceRole("member")
    public R<RequirementDeliveryEntity> openDelivery(@PathVariable Long id,
                                                     @RequestBody DeliveryBody body,
                                                     @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        requireManage(ws, id, actor);
        return R.ok(deliveries.open(ws, id, new RequirementDeliveryService.DeliveryRequest(
                body.projectId(), body.sourceBranch(), body.targetBranch(), body.title(),
                body.description(), body.workflowRunId()), actor.userId(), actor.admin()));
    }

    @Operation(summary = "List deliveries of a requirement.")
    @GetMapping("/{id}/deliveries")
    @RequireWorkspaceRole("viewer")
    public R<List<RequirementDeliveryEntity>> listDeliveries(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(deliveries.list(WorkspaceDefaults.orDefault(workspaceId), id));
    }

    @Operation(summary = "Sync delivery state from the hosting platform.")
    @PostMapping("/{id}/deliveries/sync")
    @RequireWorkspaceRole("member")
    public R<RequirementDeliveryService.SyncResult> syncDeliveries(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = WorkspaceDefaults.orDefault(workspaceId);
        RequirementActor actor = RequirementActor.from(guard.currentUser());
        requireManage(ws, id, actor);
        return R.ok(deliveries.sync(ws, id));
    }

    private void requireManage(long workspaceId, long requirementId, RequirementActor actor) {
        requirements.requireManage(requirements.require(workspaceId, requirementId),
                actor.userId(), actor.admin());
    }
}
