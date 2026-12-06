package com.aiworker.notification;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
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
import com.aiworker.agent.runtime.AgentRuntimeAggregator;
import com.aiworker.approval.ApprovalWorkflowService;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.notification.model.NotificationEntity;
import com.aiworker.notification.model.NotificationPreferenceEntity;
import com.aiworker.notification.service.NotificationService;
import com.aiworker.wiki.service.WikiRawMaterialService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.aiworker.workspace.core.config.WorkspaceDefaults;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Aggregate counts that drive global UI attention signals (sidebar badges,
 * future notification center).
 *
 * <p>Designed so the frontend can poll a single endpoint instead of fan-out
 * to every domain service. Fields with no settled "is it actually a problem"
 * semantics (failed crons / down channels / down MCP servers) are returned
 * as zero placeholders so the wire shape is stable and later phases can
 * populate them without bumping the contract.
 */
@Slf4j
@Tag(name = "Notifications")
@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final ApprovalWorkflowService approvalWorkflowService;
    private final AgentRuntimeAggregator agentRuntimeAggregator;
    private final WikiRawMaterialService wikiRawMaterialService;
    private final NotificationService notificationService;
    private final AuthService authService;

    @Operation(summary = "List the current user's notifications in a workspace")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<NotificationEntity>> list(Authentication auth,
                                            @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                            @RequestParam(value = "status", required = false) String status,
                                            @RequestParam(value = "limit", defaultValue = "50") int limit,
                                            @RequestParam(value = "offset", defaultValue = "0") int offset) {
        UserEntity user = currentUser(auth);
        return R.ok(notificationService.list(workspace(workspaceId), user.getId(), status, limit, offset));
    }

    @Operation(summary = "Unread notification count for the current user")
    @GetMapping("/unread-count")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> unreadCount(Authentication auth,
                                              @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        UserEntity user = currentUser(auth);
        long count = notificationService.unreadCount(workspace(workspaceId), user.getId());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("count", (int) Math.min(Integer.MAX_VALUE, count));
        return R.ok(payload);
    }

    @Operation(summary = "Mark one notification as read")
    @PostMapping("/{id}/read")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> markRead(Authentication auth,
                                           @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                           @PathVariable Long id) {
        UserEntity user = currentUser(auth);
        int updated = notificationService.markRead(workspace(workspaceId), user.getId(), id);
        if (updated == 0) {
            throw new aiworkerException(404, "notification not found: id=" + id
                    + ", workspaceId=" + workspace(workspaceId) + ", userId=" + user.getId());
        }
        return R.ok(Map.of("id", id, "state", "read"));
    }

    @Operation(summary = "Mark every unread notification as read")
    @PostMapping("/read-all")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> markAllRead(Authentication auth,
                                              @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        UserEntity user = currentUser(auth);
        int updated = notificationService.markAllRead(workspace(workspaceId), user.getId());
        return R.ok(Map.of("updated", updated));
    }

    @Operation(summary = "Dismiss one notification")
    @PostMapping("/{id}/dismiss")
    @RequireWorkspaceRole("viewer")
    public R<Map<String, Object>> dismiss(Authentication auth,
                                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                          @PathVariable Long id) {
        UserEntity user = currentUser(auth);
        int updated = notificationService.dismiss(workspace(workspaceId), user.getId(), id);
        if (updated == 0) {
            throw new aiworkerException(404, "notification not found: id=" + id
                    + ", workspaceId=" + workspace(workspaceId) + ", userId=" + user.getId());
        }
        return R.ok(Map.of("id", id, "state", "dismissed"));
    }

    @Operation(summary = "List the current user's notification preferences")
    @GetMapping("/preferences")
    @RequireWorkspaceRole("viewer")
    public R<List<NotificationPreferenceEntity>> preferences(Authentication auth,
                                                             @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId) {
        UserEntity user = currentUser(auth);
        return R.ok(notificationService.preferences(workspace(workspaceId), user.getId()));
    }

    public record PreferenceRequest(String category, Boolean muted, String digestMode) {
    }

    @Operation(summary = "Upsert a notification preference for one category")
    @PutMapping("/preferences")
    @RequireWorkspaceRole("viewer")
    public R<NotificationPreferenceEntity> savePreference(Authentication auth,
                                                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                                                          @RequestBody PreferenceRequest request) {
        UserEntity user = currentUser(auth);
        try {
            return R.ok(notificationService.savePreference(workspace(workspaceId), user.getId(),
                    request.category(), Boolean.TRUE.equals(request.muted()), request.digestMode()));
        } catch (IllegalArgumentException e) {
            throw new aiworkerException(400, e.getMessage());
        }
    }

    @Operation(summary = "Delete one notification")
    @DeleteMapping("/{id}")
    @RequireWorkspaceRole("viewer")
    public R<Void> delete(Authentication auth,
                          @RequestHeader(value = "X-Workspace-Id", required = false) Long workspaceId,
                          @PathVariable Long id) {
        UserEntity user = currentUser(auth);
        int updated = notificationService.dismiss(workspace(workspaceId), user.getId(), id);
        if (updated == 0) {
            throw new aiworkerException(404, "notification not found: id=" + id
                    + ", workspaceId=" + workspace(workspaceId) + ", userId=" + user.getId());
        }
        return R.ok();
    }

    private static long workspace(Long workspaceId) {
        return workspaceId == null ? WorkspaceDefaults.id() : workspaceId;
    }

    private UserEntity currentUser(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new aiworkerException(401, "authentication required");
        }
        UserEntity user = authService.findByUsername(auth.getName());
        if (user == null || user.getId() == null) {
            throw new aiworkerException(401, "user not found: username=" + auth.getName());
        }
        return user;
    }

    @Operation(summary = "Aggregated counts for the sidebar attention badges")
    @GetMapping("/summary")
    public R<Map<String, Object>> summary(Authentication auth) {
        boolean admin = isAdmin(auth);

        // Cast to int — counts won't exceed Integer.MAX_VALUE in practice
        // and the project's global Jackson config serializes Long as a string
        // (for ID precision), which would break the numeric UI badge.
        int pendingApprovals = (int) Math.min(Integer.MAX_VALUE, approvalWorkflowService.countPendingFromDb());
        int stuckAgents = admin
                ? agentRuntimeAggregator.snapshot().summary().stuck()
                : 0;
        // Cross-KB Wiki ingest failures/degradations — admin-only, mirroring
        // stuckAgents (the list view it links to spans every workspace).
        int failedWikiJobs = admin
                ? (int) Math.min(Integer.MAX_VALUE, wikiRawMaterialService.countFailures())
                : 0;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("pendingApprovals", pendingApprovals);
        payload.put("stuckAgents", stuckAgents);
        payload.put("failedWikiJobs", failedWikiJobs);
        // Reserved fields — wire shape stays stable so the frontend doesn't
        // need a fan-out when these get real semantics later.
        payload.put("failedCrons", 0);
        payload.put("downChannels", 0);
        payload.put("downMcps", 0);
        return R.ok(payload);
    }

    private boolean isAdmin(Authentication auth) {
        if (auth == null) {
            throw new aiworkerException(401, "authentication required");
        }
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch("ROLE_ADMIN"::equals);
    }
}
