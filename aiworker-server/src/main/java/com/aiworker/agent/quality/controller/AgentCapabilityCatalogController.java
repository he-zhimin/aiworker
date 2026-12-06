package com.aiworker.agent.quality.controller;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.AgentCapabilityCatalogService;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Exposes the read-only capability catalog of an agent (executor type,
 * effective model, thinking levels, enabled gate count). The workspace comes
 * from {@code X-Workspace-Id}; an agent from another tenant is rejected with
 * 403 and an unknown one with not-found semantics, so agent ids cannot be
 * probed across workspaces.
 */
@Tag(name = "Agent能力目录")
@RestController
@RequestMapping("/api/v1/agents/{agentId}/quality-capabilities")
@RequiredArgsConstructor
public class AgentCapabilityCatalogController {

    private final AgentCapabilityCatalogService catalog;
    private final AgentMapper agents;

    @Operation(summary = "Describe an agent's verification capabilities.")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<AgentCapabilityCatalogService.CapabilityCatalog> get(
            @PathVariable Long agentId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = requireAgent(agentId, workspaceId);
        return R.ok(catalog.catalog(agentId, ws));
    }

    private long requireAgent(Long agentId, Long headerWorkspaceId) {
        if (agentId == null) throw new aiworkerException(404, "Agent not found");
        AgentEntity agent = agents.selectById(agentId);
        if (agent == null) throw new aiworkerException(404, "Agent not found: agentId=" + agentId);
        long requestedWs = WorkspaceDefaults.orDefault(headerWorkspaceId);
        if (agent.getWorkspaceId() != null && !agent.getWorkspaceId().equals(requestedWs)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        return requestedWs;
    }
}
