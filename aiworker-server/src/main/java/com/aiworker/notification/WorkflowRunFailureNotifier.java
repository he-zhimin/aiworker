package com.aiworker.notification;

import com.aiworker.notification.service.NotificationService;
import com.aiworker.workspace.core.model.WorkspaceMemberEntity;
import com.aiworker.workspace.core.service.WorkspaceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Fan-out helper for "a workflow run failed" notifications. Recipients come
 * from the run's explicit {@code user:<id>} trigger tag when present, and
 * otherwise from the workspace member table — never from a hardcoded list.
 * Every failure here is swallowed: a notification problem must not turn a
 * failed run into a crashed runner thread.
 */
@Slf4j
@Service
public class WorkflowRunFailureNotifier {

    private static final String CATEGORY = "workflow_run_failed";
    private static final int MAX_BODY_CHARS = 2000;

    private final NotificationService notifications;
    private final WorkspaceService workspaces;

    public WorkflowRunFailureNotifier(NotificationService notifications, WorkspaceService workspaces) {
        this.notifications = notifications;
        this.workspaces = workspaces;
    }

    public void notifyFailure(long runId, long workspaceId, String triggeredBy, String errorMessage) {
        List<Long> recipients;
        try {
            recipients = recipients(workspaceId, triggeredBy);
        } catch (RuntimeException e) {
            log.warn("run-failure notification skipped: cannot resolve recipients, runId={}, workspaceId={}: {}",
                    runId, workspaceId, e.getMessage());
            return;
        }
        String body = errorMessage == null || errorMessage.isBlank() ? "(no message)" : errorMessage.trim();
        if (body.length() > MAX_BODY_CHARS) {
            body = body.substring(0, MAX_BODY_CHARS);
        }
        NotificationService.NotificationMessage message = new NotificationService.NotificationMessage(
                workspaceId, 0L, CATEGORY, "error", "Workflow run " + runId + " failed",
                body, "workflow_run", String.valueOf(runId), "run-failed:" + runId);
        for (Long userId : recipients) {
            try {
                notifications.publish(new NotificationService.NotificationMessage(
                        workspaceId, userId, message.category(), message.severity(), message.title(),
                        message.body(), message.resourceType(), message.resourceId(), message.dedupeKey()));
            } catch (RuntimeException e) {
                log.warn("run-failure notification not persisted: runId={}, workspaceId={}, userId={}: {}",
                        runId, workspaceId, userId, e.getMessage());
            }
        }
    }

    private List<Long> recipients(long workspaceId, String triggeredBy) {
        if (triggeredBy != null && triggeredBy.startsWith("user:")) {
            try {
                long userId = Long.parseLong(triggeredBy.substring("user:".length()).trim());
                return userId > 0 ? List.of(userId) : List.of();
            } catch (NumberFormatException e) {
                log.warn("unparseable triggeredBy tag: value={}, workspaceId={}", triggeredBy, workspaceId);
                return List.of();
            }
        }
        if (workspaceId <= 0) {
            return List.of();
        }
        List<WorkspaceMemberEntity> members = workspaces.listMembers(workspaceId);
        if (members == null || members.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (WorkspaceMemberEntity member : members) {
            if (member != null && member.getUserId() != null && member.getUserId() > 0) {
                ids.add(member.getUserId());
            }
        }
        return new ArrayList<>(ids);
    }
}
