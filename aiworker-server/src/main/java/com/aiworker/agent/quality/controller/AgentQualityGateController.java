package com.aiworker.agent.quality.controller;

import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.quality.AgentQualityGateService;
import com.aiworker.agent.quality.model.AgentQualityGateEntity;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * CRUD for an agent's verification gate definitions. The owning workspace is
 * resolved from {@code X-Workspace-Id}; an agent from another tenant is
 * rejected with 403, and an unknown agent with not-found semantics, so gate
 * ids cannot be probed across workspaces.
 */
@Tag(name = "Agent质量门禁")
@RestController
@RequestMapping("/api/v1/agents/{agentId}/quality-gates")
@RequiredArgsConstructor
public class AgentQualityGateController {

    private final AgentQualityGateService gates;
    private final AgentMapper agents;

    @Operation(summary = "List verification gates for an agent.")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<AgentQualityGateEntity>> list(@PathVariable Long agentId,
                                                @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = requireAgent(agentId, workspaceId);
        return R.ok(gates.list(agentId, ws));
    }

    @Operation(summary = "Create a verification gate for an agent.")
    @PostMapping
    @RequireWorkspaceRole("member")
    public R<AgentQualityGateEntity> create(@PathVariable Long agentId,
                                            @RequestBody AgentQualityGateService.GateDefinition body,
                                            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = requireAgent(agentId, workspaceId);
        return R.ok(gates.create(agentId, ws, body));
    }

    @Operation(summary = "Update a verification gate.")
    @PutMapping("/{gateId}")
    @RequireWorkspaceRole("member")
    public R<AgentQualityGateEntity> update(@PathVariable Long agentId,
                                            @PathVariable Long gateId,
                                            @RequestBody AgentQualityGateService.GateDefinition body,
                                            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = requireAgent(agentId, workspaceId);
        return R.ok(gates.update(agentId, ws, gateId, body));
    }

    @Operation(summary = "Delete a verification gate.")
    @DeleteMapping("/{gateId}")
    @RequireWorkspaceRole("member")
    public R<Void> delete(@PathVariable Long agentId,
                          @PathVariable Long gateId,
                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        long ws = requireAgent(agentId, workspaceId);
        gates.delete(agentId, ws, gateId);
        return R.ok();
    }

    private long requireAgent(Long agentId, Long headerWorkspaceId) {
        if (agentId == null) throw new aiworkerException("Agent not found");
        AgentEntity agent = agents.selectById(agentId);
        if (agent == null) throw new aiworkerException("Agent not found");
        long requestedWs = WorkspaceDefaults.orDefault(headerWorkspaceId);
        if (agent.getWorkspaceId() != null && !agent.getWorkspaceId().equals(requestedWs)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
        return requestedWs;
    }
}
