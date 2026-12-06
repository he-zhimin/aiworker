package com.aiworker.wiki.discovery.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.wiki.discovery.dto.DiscoverySuggestionView;
import com.aiworker.wiki.discovery.service.WikiDiscoveryService;
import com.aiworker.wiki.model.WikiKnowledgeBaseEntity;
import com.aiworker.wiki.service.WikiKnowledgeBaseService;

import java.util.List;
import java.util.Map;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Document → SOP/tool discovery review queue.
 */
@Slf4j
@Tag(name = "Wiki Discovery")
@RestController
@RequestMapping("/api/v1/wiki/knowledge-bases/{kbId}/discovery")
@RequiredArgsConstructor
public class WikiDiscoveryController {

    private final WikiDiscoveryService discoveryService;
    private final WikiKnowledgeBaseService kbService;
    private final AgentScopeGuard agentScopeGuard;

    @Operation(summary = "列出发现建议")
    @RequireWorkspaceRole("viewer")
    @GetMapping("/suggestions")
    public R<List<DiscoverySuggestionView>> list(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(value = "status", required = false) String status) {
        verifyKBWorkspace(kbId, workspaceId);
        return R.ok(discoveryService.list(kbId, status));
    }

    @Operation(summary = "扫描原始材料，生成 SOP/工具草稿建议")
    @RequireWorkspaceRole("member")
    @PostMapping("/scan")
    public R<Map<String, Object>> scan(
            @PathVariable Long kbId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody(required = false) Map<String, Object> body) {
        verifyKBWorkspace(kbId, workspaceId);
        Long rawId = asLong(body == null ? null : body.get("rawId"));
        int created = discoveryService.scan(kbId, rawId);
        return R.ok(Map.of("created", created));
    }

    @Operation(summary = "确认建议并落库")
    @RequireWorkspaceRole("member")
    @PostMapping("/suggestions/{id}/confirm")
    public R<Map<String, Object>> confirm(
            @PathVariable Long kbId,
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        verifyKBWorkspace(kbId, workspaceId);
        Long ws = WorkspaceDefaults.orDefault(workspaceId);
        return R.ok(discoveryService.confirm(id, ws));
    }

    @Operation(summary = "拒绝建议")
    @RequireWorkspaceRole("member")
    @PostMapping("/suggestions/{id}/reject")
    public R<Void> reject(
            @PathVariable Long kbId,
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        verifyKBWorkspace(kbId, workspaceId);
        discoveryService.reject(id, WorkspaceDefaults.orDefault(workspaceId));
        return R.ok(null);
    }

    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void verifyKBWorkspace(Long kbId, Long headerWorkspaceId) {
        WikiKnowledgeBaseEntity kb = kbService.getById(kbId);
        if (kb == null) {
            throw new aiworkerException(404, "Knowledge base not found");
        }
        long wsId = WorkspaceDefaults.orDefault(headerWorkspaceId);
        if (kb.getWorkspaceId() != null && !kb.getWorkspaceId().equals(wsId)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        if (kb.getAgentId() != null) {
            agentScopeGuard.require(kb.getAgentId());
        }
    }
}