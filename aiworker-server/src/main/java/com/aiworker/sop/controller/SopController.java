package com.aiworker.sop.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import com.aiworker.common.result.R;
import com.aiworker.sop.dto.SopDraftResponse;
import com.aiworker.sop.dto.SopGenerateRequest;
import com.aiworker.sop.dto.SopGraph;
import com.aiworker.sop.dto.SopValidationResult;
import com.aiworker.sop.model.SopBranchEntity;
import com.aiworker.sop.model.SopBranchVersionEntity;
import com.aiworker.sop.model.SopEntity;
import com.aiworker.sop.model.SopRevisionEntity;
import com.aiworker.sop.service.SopBranchService;
import com.aiworker.sop.service.SopGenerationService;
import com.aiworker.sop.service.SopService;
import com.aiworker.sop.service.SopStateService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;

import java.util.List;
import java.util.Map;

/**
 * SOP definition management. SOP state is conversation-scoped and surfaced
 * read-only here for operator visibility.
 */
@Slf4j
@Tag(name = "SOP")
@RestController
@RequestMapping("/api/v1/sops")
@RequiredArgsConstructor
public class SopController {

    private final SopService sopService;
    private final SopStateService stateService;
    private final SopGenerationService generationService;
    private final SopBranchService branchService;

    public record SopRewriteRequest(String instruction) {
    }

    public record BranchCreateRequest(Long agentId) {
    }

    public record BranchUpdateRequest(String name, String description, SopGraph graph,
                                      List<String> triggerIntents, String note) {
    }

    public record SopUpsertRequest(
            String name,
            String description,
            Long agentId,
            SopGraph graph,
            List<String> triggerIntents
    ) {
    }

    @Operation(summary = "列出 SOP")
    @RequireWorkspaceRole("viewer")
    @GetMapping
    public R<List<SopEntity>> list(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "agentId", required = false) Long agentId) {
        return R.ok(sopService.list(workspaceId, status, agentId));
    }

    @Operation(summary = "获取 SOP")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/{id}")
    public R<SopEntity> get(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(sopService.require(id, workspaceId));
    }

    @Operation(summary = "创建 SOP")
    @RequireWorkspaceRole("member")
    @PostMapping
    public R<SopEntity> create(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody SopUpsertRequest request) {
        return R.ok(sopService.create(workspaceId, request.agentId(), request.name(),
                request.description(), request.graph(), request.triggerIntents(), null));
    }

    @Operation(summary = "更新 SOP")
    @RequireWorkspaceRole("member")
    @PutMapping("/{id}")
    public R<SopEntity> update(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody SopUpsertRequest request) {
        return R.ok(sopService.update(id, workspaceId, request.name(), request.description(),
                request.graph(), request.triggerIntents()));
    }

    @Operation(summary = "导入 StaffDeck SkillCard JSON 为 SOP 草稿")
    @RequireWorkspaceRole("member")
    @PostMapping("/import")
    public R<SopEntity> importCard(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(value = "agentId", required = false) Long agentId,
            @RequestBody SopGraph card) {
        return R.ok(sopService.create(workspaceId, agentId, card.getName(), card.getDescription(),
                card, card.getTriggerIntents(), null));
    }

    @Operation(summary = "从自然语言/文档生成 SOP 草稿")
    @RequireWorkspaceRole("member")
    @PostMapping("/generate")
    public R<SopDraftResponse> generate(@RequestBody SopGenerateRequest request) {
        return R.ok(generationService.generate(request));
    }

    @Operation(summary = "按指令改写现有 SOP 草稿")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/rewrite")
    public R<SopDraftResponse> rewrite(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody SopRewriteRequest request) {
        SopEntity sop = sopService.require(id, workspaceId);
        return R.ok(generationService.rewrite(sopService.parseGraph(sop), sop.getName(),
                sop.getDescription(), sopService.parseTriggers(sop),
                request == null ? null : request.instruction()));
    }

    @Operation(summary = "列出 SOP 的员工级分支")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/{id}/branches")
    public R<List<SopBranchEntity>> listBranches(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(branchService.listBranches(id, workspaceId));
    }

    @Operation(summary = "为员工创建 SOP 分支")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/branches")
    public R<SopBranchEntity> createBranch(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody BranchCreateRequest request) {
        return R.ok(branchService.ensureBranch(id, request == null ? null : request.agentId(),
                workspaceId, null));
    }

    @Operation(summary = "编辑员工 SOP 分支")
    @RequireWorkspaceRole("member")
    @PutMapping("/branches/{branchId}")
    public R<SopBranchEntity> updateBranch(
            @PathVariable Long branchId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody BranchUpdateRequest request) {
        return R.ok(branchService.updateBranch(branchId, workspaceId, request.name(),
                request.description(), request.graph(), request.triggerIntents(), request.note()));
    }

    @Operation(summary = "从主版本同步员工分支")
    @RequireWorkspaceRole("member")
    @PostMapping("/branches/{branchId}/sync")
    public R<SopBranchEntity> syncBranch(
            @PathVariable Long branchId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(branchService.syncBranch(branchId, workspaceId));
    }

    @Operation(summary = "把员工分支晋升为主版本")
    @RequireWorkspaceRole("member")
    @PostMapping("/branches/{branchId}/promote")
    public R<SopEntity> promoteBranch(
            @PathVariable Long branchId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(branchService.promoteBranch(branchId, workspaceId, null));
    }

    @Operation(summary = "员工分支版本历史")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/branches/{branchId}/versions")
    public R<List<SopBranchVersionEntity>> branchVersions(
            @PathVariable Long branchId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(branchService.listVersions(branchId, workspaceId));
    }

    @Operation(summary = "回滚员工分支到指定版本")
    @RequireWorkspaceRole("member")
    @PostMapping("/branches/{branchId}/versions/{version}/rollback")
    public R<SopBranchEntity> rollbackBranch(
            @PathVariable Long branchId,
            @PathVariable String version,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(branchService.rollbackBranch(branchId, version, workspaceId));
    }

    @Operation(summary = "复制 SOP 为新的草稿")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/duplicate")
    public R<SopEntity> duplicate(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody(required = false) Map<String, String> body) {
        String name = body == null ? null : body.get("name");
        return R.ok(sopService.duplicate(id, workspaceId, name, null));
    }

    @Operation(summary = "SOP 版本历史")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/{id}/revisions")
    public R<List<SopRevisionEntity>> revisions(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(sopService.listRevisions(id, workspaceId));
    }

    @Operation(summary = "回滚到指定版本（恢复为 draft）")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/revisions/{version}/rollback")
    public R<SopEntity> rollback(
            @PathVariable Long id,
            @PathVariable String version,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(sopService.rollback(id, version, workspaceId));
    }

    @Operation(summary = "校验 SOP 图（未保存也可）")
    @RequireWorkspaceRole("viewer")
    @PostMapping("/validate")
    public R<SopValidationResult> validate(@RequestBody SopGraph graph) {
        return R.ok(sopService.validate(graph));
    }

    @Operation(summary = "校验已保存的 SOP")
    @RequireWorkspaceRole("viewer")
    @PostMapping("/{id}/validate")
    public R<SopValidationResult> validateSaved(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        SopEntity sop = sopService.require(id, workspaceId);
        return R.ok(sopService.validate(sopService.parseGraph(sop)));
    }

    @Operation(summary = "发布 SOP")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/publish")
    public R<SopEntity> publish(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(sopService.publish(id, workspaceId));
    }

    @Operation(summary = "归档 SOP")
    @RequireWorkspaceRole("member")
    @PostMapping("/{id}/archive")
    public R<SopEntity> archive(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        return R.ok(sopService.archive(id, workspaceId));
    }

    @Operation(summary = "删除 SOP")
    @RequireWorkspaceRole("member")
    @DeleteMapping("/{id}")
    public R<Void> delete(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        sopService.delete(id, workspaceId);
        return R.ok(null);
    }

    @Operation(summary = "查看会话的 SOP 运行状态")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/conversations/{conversationId}/state")
    public R<String> conversationState(@PathVariable String conversationId) {
        return R.ok(stateService.describeStatus(conversationId));
    }

    @Operation(summary = "取消会话的活动 SOP")
    @RequireWorkspaceRole("member")
    @PostMapping("/conversations/{conversationId}/cancel")
    public R<Void> cancelConversation(@PathVariable String conversationId) {
        stateService.cancel(conversationId);
        return R.ok(null);
    }
}