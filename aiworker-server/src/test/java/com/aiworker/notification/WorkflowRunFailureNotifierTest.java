package com.aiworker.notification;

import com.aiworker.notification.service.NotificationService;
import com.aiworker.workspace.core.model.WorkspaceMemberEntity;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowRunFailureNotifierTest {

    private NotificationService notifications;
    private WorkspaceService workspaces;
    private WorkflowRunFailureNotifier notifier;

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationService.class);
        workspaces = mock(WorkspaceService.class);
        notifier = new WorkflowRunFailureNotifier(notifications, workspaces);
    }

    @Test
    void notifiesEveryWorkspaceMemberWithDedupedRunKey() {
        when(workspaces.listMembers(3L)).thenReturn(List.of(member(7L), member(8L)));

        notifier.notifyFailure(9L, 3L, "trigger:12", "boom");

        verify(notifications).publish(eq(message(7L)));
        verify(notifications).publish(eq(message(8L)));
    }

    @Test
    void explicitUserTriggerNotifiesOnlyThatUser() {
        notifier.notifyFailure(9L, 3L, "user:7", "boom");

        verify(notifications).publish(eq(message(7L)));
        verify(notifications, never()).publish(eq(message(8L)));
        verify(workspaces, never()).listMembers(3L);
    }

    @Test
    void duplicateMemberIdsAreNotifiedOnce() {
        when(workspaces.listMembers(3L)).thenReturn(List.of(member(7L), member(7L), member(8L)));

        notifier.notifyFailure(9L, 3L, null, "boom");

        verify(notifications, times(1)).publish(eq(message(7L)));
        verify(notifications).publish(eq(message(8L)));
    }

    @Test
    void blankErrorGetsPlaceholderBody() {
        when(workspaces.listMembers(3L)).thenReturn(List.of(member(7L)));

        notifier.notifyFailure(9L, 3L, null, "  ");

        verify(notifications).publish(new NotificationService.NotificationMessage(
                3L, 7L, "workflow_run_failed", "error", "Workflow run 9 failed",
                "(no message)", "workflow_run", "9", "run-failed:9"));
    }

    @Test
    void publishFailureDoesNotPropagate() {
        when(workspaces.listMembers(3L)).thenReturn(List.of(member(7L), member(8L)));
        doThrow(new RuntimeException("db down")).when(notifications).publish(message(7L));

        notifier.notifyFailure(9L, 3L, null, "boom");

        verify(notifications).publish(eq(message(8L)));
    }

    @Test
    void memberLookupFailureDoesNotPropagate() {
        when(workspaces.listMembers(3L)).thenThrow(new RuntimeException("db down"));

        notifier.notifyFailure(9L, 3L, null, "boom");

        verify(notifications, never()).publish(any());
    }

    private static NotificationService.NotificationMessage message(long userId) {
        return new NotificationService.NotificationMessage(3L, userId, "workflow_run_failed", "error",
                "Workflow run 9 failed", "boom", "workflow_run", "9", "run-failed:9");
    }

    private static WorkspaceMemberEntity member(long userId) {
        WorkspaceMemberEntity entity = new WorkspaceMemberEntity();
        entity.setUserId(userId);
        entity.setWorkspaceId(3L);
        return entity;
    }
}
