package com.aiworker.agent.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.aiworker.channel.web.Utf8SseEmitter;
import com.aiworker.agent.AgentService;
import com.aiworker.agent.AgentState;
import com.aiworker.agent.model.AgentEntity;
import com.aiworker.agent.service.AvatarStorageService;
import com.aiworker.agent.service.AgentGenerationService;
import com.aiworker.agent.service.AgentRosterStatsService;
import com.aiworker.agent.service.AgentWorkspaceRebindService;
import com.aiworker.auth.service.AgentAccessService;
import com.aiworker.agent.vo.AgentCapabilitiesVO;
import com.aiworker.agent.vo.AgentDraftVO;
import com.aiworker.agent.vo.AgentWorkspaceVO;
import com.aiworker.audit.service.AuditEventService;
import com.aiworker.llm.model.ModelConfigEntity;
import com.aiworker.llm.routing.ProviderRouter;
import com.aiworker.llm.service.ModelCapabilityService;
import com.aiworker.llm.service.ModelConfigService;
import com.aiworker.system.model.SystemSettingsDTO;
import com.aiworker.system.service.SystemSettingService;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.service.WorkspaceService;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * Agent 管理接口
 *
 * @author aiworker Team
 */
@Tag(name = "Agent管理")
@Slf4j
@RestController
@RequestMapping("/api/v1/agents")
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;
    private final AuditEventService auditEventService;
    private final AuthService authService;
    private final WorkspaceService workspaceService;
    private final ModelConfigService modelConfigService;
    private final ModelCapabilityService modelCapabilityService;
    private final ProviderRouter providerRouter;
    private final SystemSettingService systemSettingService;
    private final AgentGenerationService agentGenerationService;
    private final AgentRosterStatsService agentRosterStatsService;
    private final AgentWorkspaceRebindService agentWorkspaceRebindService;
    private final AvatarStorageService avatarStorageService;
    private final AgentAccessService agentAccessService;
    private final ObjectMapper objectMapper;
    private final ExecutorService sseExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @Operation(summary = "获取Agent列表")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<AgentEntity>> list(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestParam(value = "enabled", required = false) Boolean enabled,
            Authentication auth) {
        // 无 header 时强制使用默认 workspace，不返回全局数据
        long wsId = WorkspaceDefaults.orDefault(workspaceId);
        // enabled=true: chat selectors hide disabled agents.
        // enabled=null: admin management page sees enabled + disabled.
        List<AgentEntity> agents = agentService.listAgentsByWorkspace(wsId, enabled);
        return R.ok(filterVisibleAgents(agents, auth));
    }

    @Operation(summary = "获取全部可见工作区的员工（员工页全貌，含所属工作区名）")
    @GetMapping("/all")
    public R<List<AgentWorkspaceVO>> listAllWorkspaces(Authentication auth) {
        // 跨工作区聚合：不读 X-Workspace-Id，数据范围 = 当前用户可见的工作区
        Long userId = resolveUserId(auth);
        List<AgentWorkspaceVO> agents =
                agentService.listAgentsAcrossWorkspaces(userId, isSystemAdmin(auth));
        // 员工可见范围：admin / all 不限；assigned 仅返回映射表中的员工。
        Set<Long> visibleIds = agentAccessService.visibleAgentIds(currentUser(auth));
        if (visibleIds != null) {
            agents = agents.stream()
                    .filter(agent -> agent.getId() != null && visibleIds.contains(agent.getId()))
                    .toList();
        }
        // 卡片底部「资料 / 技能 / 工具」统计：三条 GROUP BY 查询批量补齐，避免前端 N+1。
        agentRosterStatsService.attach(agents);
        return R.ok(agents);
    }

    @Operation(summary = "上传员工自定义头像")
    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequireWorkspaceRole("member")
    public R<Map<String, String>> uploadAvatar(@RequestPart("file") MultipartFile file) throws IOException {
        return R.ok(Map.of("url", avatarStorageService.storeAgentAvatar(file)));
    }

    @Operation(summary = "获取Agent详情")
    @GetMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<AgentEntity> get(@PathVariable Long id,
                              @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent.getWorkspaceId(), workspaceId);
        return R.ok(agent);
    }

    @Operation(summary = "获取Agent当前能力（modality 集合 + sidecar 配置），用于聊天页提示条")
    @GetMapping("/{id}/capabilities")
    @RequireWorkspaceRole("viewer")
    public R<AgentCapabilitiesVO> capabilities(
            @PathVariable Long id,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent.getWorkspaceId(), workspaceId);

        ModelConfigEntity primary;
        try {
            // Chat UI default: honour the same precedence the runtime uses when
            // there is no conversation pin — Agent model override → preferred
            // provider/model chain → global default.
            primary = providerRouter.resolveAgentPrimary(id, agent.getModelName());
        } catch (Exception e) {
            primary = null;
        }
        // resolveAgentPrimary returns null (rather than throwing) when neither the
        // agent, its preferred chain, nor a global default model is configured. A
        // try/catch cannot guard that, so check explicitly — otherwise the NPE here
        // turns every employee switch into a 500 and the chat page silently loses
        // its model hint.
        if (primary == null) {
            return R.ok(AgentCapabilitiesVO.builder()
                    .agentId(id)
                    .modelName("")
                    .providerId("")
                    .modalities(List.of())
                    .preferredModels(List.of())
                    .build());
        }
        java.util.Set<ModelCapabilityService.Modality> modalities =
                modelCapabilityService.resolve(primary.getModelName(), primary.getModalities());

        SystemSettingsDTO settings = systemSettingService.getSettings();
        Long visionId = settings.getDefaultVisionModelId();
        Long videoId = settings.getDefaultVideoModelId();

        List<AgentCapabilitiesVO.AgentModelOption> preferredModels = providerRouter
                .resolveAgentModelOptions(id, agent.getModelName())
                .stream()
                .map(m -> AgentCapabilitiesVO.AgentModelOption.builder()
                        .providerId(m.getProvider())
                        .modelName(m.getModelName())
                        .name(m.getName() != null ? m.getName() : m.getModelName())
                        .build())
                .toList();

        return R.ok(AgentCapabilitiesVO.builder()
                .agentId(id)
                .modelName(primary.getModelName())
                .providerId(primary.getProvider())
                .modalities(modalities.stream().map(Enum::name).toList())
                .defaultVisionModelId(visionId)
                .defaultVisionModelLabel(resolveSidecarLabel(visionId))
                .defaultVideoModelId(videoId)
                .defaultVideoModelLabel(resolveSidecarLabel(videoId))
                .preferredModels(preferredModels)
                .build());
    }

    private String resolveSidecarLabel(Long modelId) {
        if (modelId == null) return null;
        try {
            ModelConfigEntity m = modelConfigService.getModel(modelId);
            return m == null ? null : m.getProvider() + " / " + m.getModelName();
        } catch (Exception e) {
            return null;
        }
    }

    @Operation(summary = "根据一句话需求生成员工草稿（不落库）")
    @PostMapping("/generate")
    @RequireWorkspaceRole("admin")
    public R<AgentDraftVO> generate(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody GenerateRequest request) {
        long wsId = WorkspaceDefaults.orDefault(workspaceId);
        return R.ok(agentGenerationService.generateDraft(request.getRequirement(), wsId));
    }

    @Operation(summary = "创建Agent")
    @PostMapping
    @RequireWorkspaceRole("admin")
    public R<AgentEntity> create(
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
            @RequestBody AgentEntity agent,
            Authentication auth) {
        // 始终注入 workspace_id，无 header 时使用默认
        agent.setWorkspaceId(WorkspaceDefaults.orDefault(workspaceId));
        // RFC-077 §4.4: 记录创建者，让 member 后续可删除自建 Agent
        agent.setCreatorUserId(resolveUserId(auth));
        // 模型选择属于管理员配置：普通账号创建员工时不接受 modelName 覆盖。
        if (!isSystemAdmin(auth)) {
            agent.setModelName(null);
        }
        AgentEntity created = agentService.createAgent(agent);
        auditEventService.record("CREATE", "AGENT", String.valueOf(created.getId()), created.getName(), null);
        return R.ok(created);
    }

    @Operation(summary = "更新Agent")
    @PutMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<AgentEntity> update(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                 @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                 Authentication auth) {
        AgentEntity existing = agentService.getAgent(id);
        verifyResourceWorkspace(existing.getWorkspaceId(), workspaceId);

        // 与删除保持同一写权限模型：全局管理员 / workspace 管理员 / 创建者本人。
        Long userId = resolveUserId(auth);
        boolean systemAdmin = isSystemAdmin(auth);
        boolean workspaceAdmin = !systemAdmin
                && workspaceService.hasPermission(existing.getWorkspaceId(), userId, "admin");
        boolean isCreator = existing.getCreatorUserId() != null
                && userId.equals(existing.getCreatorUserId());
        if (!systemAdmin && !workspaceAdmin && !isCreator) {
            throw new aiworkerException("err.agent.update_forbidden", 403,
                    "Only the creator or a workspace admin can update this Agent");
        }

        AgentEntity agent = objectMapper.convertValue(body, AgentEntity.class);
        // 普通账号即使能编辑员工，也不能改管理员设置的模型覆盖。
        if (!isSystemAdmin(auth)) {
            agent.setModelName(existing.getModelName());
        }
        if (!body.containsKey("primaryKbId")) {
            agent.setPrimaryKbId(existing.getPrimaryKbId());
        }

        long currentWorkspaceId = WorkspaceDefaults.orDefault(existing.getWorkspaceId());
        long targetWorkspaceId = agent.getWorkspaceId() == null ? currentWorkspaceId : agent.getWorkspaceId();
        // 改绑要求对目标工作区具备管理员权限；源工作区仍按上面的创建者/管理员规则鉴权。
        if (targetWorkspaceId != currentWorkspaceId
                && !systemAdmin
                && !workspaceService.hasPermission(targetWorkspaceId, userId, "admin")) {
            throw new aiworkerException("err.workspace.insufficient_permission", 403,
                    "权限不足：需要目标工作区的 admin 角色才能迁移员工");
        }

        agent.setId(id);
        agent.setWorkspaceId(targetWorkspaceId);
        AgentEntity updated = targetWorkspaceId != currentWorkspaceId
                ? agentWorkspaceRebindService.rebind(existing, agent)
                : agentService.updateAgent(agent);
        auditEventService.record("UPDATE", "AGENT", String.valueOf(id), updated.getName(),
                targetWorkspaceId != currentWorkspaceId
                        ? "workspace=" + currentWorkspaceId + "->" + targetWorkspaceId
                        : null);
        return R.ok(updated);
    }

    @Operation(summary = "删除Agent")
    @DeleteMapping("/{id}")
    @RequireWorkspaceRole("member")
    public R<Void> delete(@PathVariable Long id,
                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                          Authentication auth) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent.getWorkspaceId(), workspaceId);

        // RFC-077 §4.4: 三选一鉴权 — 系统 admin / workspace admin+ / 创建者本人
        Long userId = resolveUserId(auth);
        boolean systemAdmin = isSystemAdmin(auth);
        boolean workspaceAdmin = !systemAdmin
                && workspaceService.hasPermission(agent.getWorkspaceId(), userId, "admin");
        boolean isCreator = userId.equals(agent.getCreatorUserId());
        if (!systemAdmin && !workspaceAdmin && !isCreator) {
            throw new aiworkerException("err.agent.delete_forbidden", 403,
                    "Only the creator or a workspace admin can delete this Agent");
        }

        agentService.deleteAgent(id);
        auditEventService.record("DELETE", "AGENT", String.valueOf(id), agent.getName(), null);
        return R.ok();
    }

    @Operation(summary = "流式对话（SSE）")
    @GetMapping("/{id}/chat/stream")
    @RequireWorkspaceRole("viewer")
    public SseEmitter chatStream(
            @PathVariable Long id,
            @RequestParam String message,
            @RequestParam(defaultValue = "default") String conversationId,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent != null ? agent.getWorkspaceId() : null, workspaceId);
        verifyAgentEnabled(agent);

        // RFC-058 PR-1: Utf8SseEmitter 显式 charset=UTF-8，防止中文 SSE 乱码
        SseEmitter emitter = new Utf8SseEmitter(5 * 60 * 1000L);
        sseExecutor.execute(() -> {
            try {
                agentService.chatStream(id, message, conversationId)
                        .doOnNext(chunk -> {
                            try {
                                emitter.send(SseEmitter.event().name("message").data(chunk));
                            } catch (IOException e) {
                                log.warn("SSE send error: {}", e.getMessage());
                            }
                        })
                        .doOnComplete(() -> {
                            try {
                                emitter.send(SseEmitter.event().name("done").data("[DONE]"));
                                emitter.complete();
                            } catch (IOException e) {
                                emitter.completeWithError(e);
                            }
                        })
                        .doOnError(emitter::completeWithError)
                        .subscribe();
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }

    @Operation(summary = "同步对话")
    @PostMapping("/{id}/chat")
    @RequireWorkspaceRole("member")
    public R<String> chat(
            @PathVariable Long id,
            @RequestBody ChatRequest request,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent != null ? agent.getWorkspaceId() : null, workspaceId);
        verifyAgentEnabled(agent);
        return R.ok(agentService.chat(id, request.getMessage(), request.getConversationId()));
    }

    @Operation(summary = "执行复杂任务（Plan-Execute）")
    @PostMapping("/{id}/execute")
    @RequireWorkspaceRole("member")
    public R<String> execute(
            @PathVariable Long id,
            @RequestBody ChatRequest request,
            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent != null ? agent.getWorkspaceId() : null, workspaceId);
        verifyAgentEnabled(agent);
        return R.ok(agentService.execute(id, request.getMessage(), request.getConversationId()));
    }

    @Operation(summary = "获取Agent运行状态")
    @GetMapping("/{id}/state")
    @RequireWorkspaceRole("viewer")
    public R<AgentState> getState(@PathVariable Long id,
                                   @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        AgentEntity agent = agentService.getAgent(id);
        verifyResourceWorkspace(agent != null ? agent.getWorkspaceId() : null, workspaceId);
        return R.ok(agentService.getAgentState(id));
    }

    @lombok.Data
    public static class ChatRequest {
        private String message;
        private String conversationId = "default";
    }

    @lombok.Data
    public static class GenerateRequest {
        private String requirement;
    }

    /**
     * 校验目标资源实际归属的 workspace 与请求 header 一致。
     * 防止 "在 workspace A 鉴权，操作 workspace B 资源" 的跨域攻击。
     */
    private void verifyResourceWorkspace(Long resourceWorkspaceId, Long headerWorkspaceId) {
        long requestedWs = WorkspaceDefaults.orDefault(headerWorkspaceId);
        if (resourceWorkspaceId != null && !resourceWorkspaceId.equals(requestedWs)) {
            throw new aiworkerException("err.common.wrong_workspace", 403, "资源不属于当前工作区");
        }
    }

    /**
     * Block runtime calls against an agent flagged as disabled.
     *
     * <p>{@code AgentService#getOrBuildAgent} also checks the flag, but only on
     * a cache miss — once the {@code BaseAgent} instance is warm, a flip to
     * disabled would silently keep serving requests until something else
     * invalidates the cache. Enforcing here at the controller closes that gap
     * for every external entry point.
     */
    private void verifyAgentEnabled(AgentEntity agent) {
        if (agent != null && !Boolean.TRUE.equals(agent.getEnabled())) {
            throw new aiworkerException("err.agent.disabled", 409, "Agent 已禁用: " + agent.getName());
        }
    }

    private UserEntity currentUser(Authentication auth) {
        if (auth == null) {
            return null;
        }
        return authService.findByUsername(auth.getName());
    }

    private List<AgentEntity> filterVisibleAgents(List<AgentEntity> agents, Authentication auth) {
        Set<Long> visibleIds = agentAccessService.visibleAgentIds(currentUser(auth));
        if (visibleIds == null) {
            return agents;
        }
        return agents.stream()
                .filter(agent -> agent.getId() != null && visibleIds.contains(agent.getId()))
                .toList();
    }

    private Long resolveUserId(Authentication auth) {
        if (auth == null) {
            throw new aiworkerException("err.auth.unauthenticated", 401, "Not authenticated");
        }
        UserEntity user = authService.findByUsername(auth.getName());
        if (user == null) {
            throw new aiworkerException("err.auth.user_not_found", 401, "User not found: " + auth.getName());
        }
        return user.getId();
    }

    private boolean isSystemAdmin(Authentication auth) {
        if (auth == null) {
            return false;
        }
        UserEntity user = authService.findByUsername(auth.getName());
        return user != null && "admin".equalsIgnoreCase(user.getRole());
    }
}
