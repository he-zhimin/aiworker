package com.aiworker.goal.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.goal.model.GoalCreateRequest;
import com.aiworker.goal.model.GoalEntity;
import com.aiworker.goal.model.GoalEventEntity;
import com.aiworker.goal.model.GoalResponse;
import com.aiworker.goal.model.GoalUpdateRequest;
import com.aiworker.goal.service.GoalService;
import com.aiworker.workspace.conversation.ConversationService;
import com.aiworker.workspace.conversation.model.ConversationEntity;

import java.util.List;
import java.util.Map;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

/**
 * REST surface for persistent goals.
 *
 * <p>Authorization model: every write authorizes the caller against the
 * goal's bound conversation via
 * {@link ConversationService#isConversationOwner}, mirroring the
 * {@code SubagentController} pattern. Read endpoints follow the same rule
 * so non-owners cannot enumerate someone else's goals by guessing IDs.
 *
 * <p>Snowflake IDs are serialized as strings by the project-wide Jackson
 * config (see CLAUDE.md "ID Handling"); request DTOs accept either number
 * or string forms.
 */
@Slf4j
@Tag(name = "Goals")
@RestController
@RequestMapping("/api/v1/goals")
@RequiredArgsConstructor
public class GoalController {

    private final GoalService goalService;
    private final ConversationService conversationService;

    @Operation(summary = "Create a persistent goal for a conversation")
    @PostMapping
    public R<GoalResponse> create(@RequestBody GoalCreateRequest req, Authentication auth) {
        String username = currentUsername(auth);
        requireOwner(req.getConversationId(), username);
        // Derive agentId/workspaceId from the conversation itself so the
        // caller cannot attribute the goal to an unrelated agent/workspace
        // they don't own. The request fields for these two are intentionally
        // ignored — audit, memory sync, listing, and future policy hooks all
        // assume the goal mirrors its conversation's identity.
        ConversationEntity conv = conversationService.findByConversationId(req.getConversationId());
        if (conv == null) {
            throw new aiworkerException("err.goal.conversation_not_found", 404,
                    "Conversation not found: " + req.getConversationId());
        }
        if (conv.getAgentId() == null) {
            throw new aiworkerException("err.goal.conversation_has_no_agent", 409,
                    "Conversation " + req.getConversationId() + " has no bound agent");
        }
        req.setAgentId(conv.getAgentId());
        req.setWorkspaceId(WorkspaceDefaults.orDefault(conv.getWorkspaceId()));
        GoalEntity g = goalService.create(req, username);
        return R.ok(goalService.toResponse(g));
    }

    @Operation(summary = "Get the active goal bound to a conversation (or null)")
    @GetMapping("/by-conversation/{conversationId}")
    public R<GoalResponse> findActive(@PathVariable String conversationId, Authentication auth) {
        // 新建会话在首条消息落库前不存在。没有会话就不可能有目标，
        // 直接返回 null，避免首屏请求被误判成「非 owner」而 403。
        if (!conversationService.conversationExists(conversationId)) {
            return R.ok(null);
        }
        requireOwner(conversationId, currentUsername(auth));
        return R.ok(goalService.toResponse(goalService.findActiveByConversation(conversationId)));
    }

    @Operation(summary = "Get goal detail by id")
    @GetMapping("/{id}")
    public R<GoalResponse> get(@PathVariable Long id, Authentication auth) {
        GoalEntity g = goalService.getById(id);
        requireOwner(g.getConversationId(), currentUsername(auth));
        return R.ok(goalService.toResponse(g));
    }

    @Operation(summary = "Get the event timeline for a goal")
    @GetMapping("/{id}/events")
    public R<List<GoalEventEntity>> events(@PathVariable Long id,
                                            @RequestParam(defaultValue = "100") int limit,
                                            Authentication auth) {
        GoalEntity g = goalService.getById(id);
        requireOwner(g.getConversationId(), currentUsername(auth));
        return R.ok(goalService.listEvents(id, limit));
    }

    @Operation(summary = "List goals (optionally filtered by status)")
    @GetMapping
    public R<List<GoalResponse>> list(@RequestParam(required = false) String status,
                                     @RequestParam(defaultValue = "50") int limit,
                                     Authentication auth) {
        // List is owner-scoped — only your own goals are visible.
        return R.ok(goalService.toResponseList(goalService.list(status, currentUsername(auth), limit)));
    }

    @Operation(summary = "Sparse update of a non-terminal goal")
    @PatchMapping("/{id}")
    public R<GoalResponse> update(@PathVariable Long id,
                                 @RequestBody GoalUpdateRequest req,
                                 Authentication auth) {
        GoalEntity g = goalService.getById(id);
        String username = currentUsername(auth);
        requireOwner(g.getConversationId(), username);
        return R.ok(goalService.toResponse(goalService.update(id, req, username)));
    }

    @Operation(summary = "Pause an active goal")
    @PostMapping("/{id}/pause")
    public R<GoalResponse> pause(@PathVariable Long id, Authentication auth) {
        GoalEntity g = goalService.getById(id);
        String username = currentUsername(auth);
        requireOwner(g.getConversationId(), username);
        return R.ok(goalService.toResponse(goalService.pause(id, username)));
    }

    @Operation(summary = "Resume a paused goal")
    @PostMapping("/{id}/resume")
    public R<GoalResponse> resume(@PathVariable Long id, Authentication auth) {
        GoalEntity g = goalService.getById(id);
        String username = currentUsername(auth);
        requireOwner(g.getConversationId(), username);
        return R.ok(goalService.toResponse(goalService.resume(id, username)));
    }

    @Operation(summary = "Abandon a goal (terminal)")
    @PostMapping("/{id}/abandon")
    public R<GoalResponse> abandon(@PathVariable Long id, Authentication auth) {
        GoalEntity g = goalService.getById(id);
        String username = currentUsername(auth);
        requireOwner(g.getConversationId(), username);
        return R.ok(goalService.toResponse(goalService.abandon(id, username)));
    }

    @Operation(summary = "Append a sub-criterion to an active goal")
    @PostMapping("/{id}/criteria")
    public R<GoalResponse> addCriterion(@PathVariable Long id,
                                       @RequestBody Map<String, String> body,
                                       Authentication auth) {
        GoalEntity g = goalService.getById(id);
        String username = currentUsername(auth);
        requireOwner(g.getConversationId(), username);
        String criterion = body != null ? body.get("criterion") : null;
        return R.ok(goalService.toResponse(goalService.appendCriterion(id, criterion, username)));
    }

    // ==================== Helpers ====================

    private String currentUsername(Authentication auth) {
        return auth != null ? auth.getName() : "anonymous";
    }

    private void requireOwner(String conversationId, String username) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new aiworkerException("err.goal.bad_request", 400, "conversationId required");
        }
        if (!conversationService.isConversationOwner(conversationId, username)) {
            throw new aiworkerException("err.goal.forbidden", 403,
                    "Not the owner of conversation " + conversationId);
        }
    }
}
