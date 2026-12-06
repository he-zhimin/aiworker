package com.aiworker.channel.feishu.cards.tool_guard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lark.oapi.event.cardcallback.model.CallBackAction;
import com.lark.oapi.event.cardcallback.model.CallBackContext;
import com.lark.oapi.event.cardcallback.model.CallBackOperator;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerData;
import com.lark.oapi.event.cardcallback.model.P2CardActionTriggerResponse;
import com.aiworker.approval.ApprovalService;
import com.aiworker.approval.ApprovalWorkflowService;
import com.aiworker.approval.PendingApproval;
import com.aiworker.approval.ResolveOutcome;
import com.aiworker.channel.feishu.FeishuChannelAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pin the Feishu tool-guard card callback contract:
 *
 * <ul>
 *   <li>the platform callback receives an ack response before the workflow
 *       resolve runs (Feishu kills callbacks slower than ~3s) — resolve is
 *       handed to {@code adapter.runAsync}</li>
 *   <li>a failed / raced resolve is reported back into the chat with the
 *       approval id, since the ack card cannot carry the outcome</li>
 *   <li>agent approvals keep the synchronous synthetic /approve injection
 *       and the requester==clicker guard</li>
 * </ul>
 */
class FeishuToolGuardCardHandlerTest {

    private ApprovalService approvalService;
    private ApprovalWorkflowService workflowService;
    private FeishuChannelAdapter adapter;
    private ToolGuardButtonValue buttonValue;
    private ToolGuardCardHandler handler;
    private final List<Runnable> asyncTasks = new ArrayList<>();

    @BeforeEach
    void setUp() {
        approvalService = mock(ApprovalService.class);
        workflowService = mock(ApprovalWorkflowService.class);
        adapter = mock(FeishuChannelAdapter.class);
        buttonValue = new ToolGuardButtonValue(new ObjectMapper());
        handler = new ToolGuardCardHandler(approvalService, workflowService, buttonValue);
        doAnswer(inv -> {
            asyncTasks.add(inv.getArgument(0));
            return null;
        }).when(adapter).runAsync(any());
    }

    @Test
    @DisplayName("wf- approval: callback is acked before resolve runs")
    void workflowApprovalAcksBeforeResolving() {
        stubPending("wf-run1-1", null);
        when(workflowService.resolve(eq("wf-run1-1"), eq("ou_clicker"), eq("approved")))
                .thenReturn(ResolveOutcome.alreadyResolved("wf-run1-1"));

        P2CardActionTriggerResponse resp = handler.handle(adapter, data("wf-run1-1", "oc_chat"));

        assertNotNull(resp, "callback must return an ack response");
        assertNotNull(resp.getCard(), "ack card replaces the clickable card");
        verify(workflowService, never()).resolve(anyString(), anyString(), anyString());
        assertEquals(1, asyncTasks.size(), "resolve must be deferred to the async worker");
    }

    @Test
    @DisplayName("wf- approval: successful async resolve sends no extra message")
    void workflowApprovalSuccessIsSilentAfterAck() {
        stubPending("wf-run1-2", null);
        when(workflowService.resolve(anyString(), anyString(), anyString()))
                .thenReturn(ResolveOutcome.resolved(
                        pending("wf-run1-2", null), "approved", true, 1));

        handler.handle(adapter, data("wf-run1-2", "oc_chat"));
        asyncTasks.forEach(Runnable::run);

        verify(adapter, never()).sendMessage(anyString(), anyString());
    }

    @Test
    @DisplayName("wf- approval: raced resolve reports the current state with the approval id")
    void workflowApprovalRaceReportsCurrentState() {
        stubPending("wf-run1-3", null);
        when(workflowService.resolve(anyString(), anyString(), anyString()))
                .thenReturn(ResolveOutcome.alreadyResolved("wf-run1-3"));

        handler.handle(adapter, data("wf-run1-3", "oc_chat"));
        asyncTasks.forEach(Runnable::run);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(adapter).sendMessage(eq("oc_chat"), text.capture());
        assertTrue(text.getValue().contains("wf-run1-3"), "通知必须带审批单号");
        assertTrue(text.getValue().contains("already_resolved"), "通知必须带当前实际状态");
    }

    @Test
    @DisplayName("wf- approval: resolve failure falls back to a chat message")
    void workflowApprovalFailureFallsBackToChatMessage() {
        stubPending("wf-run1-4", null);
        when(workflowService.resolve(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("db down"));

        handler.handle(adapter, data("wf-run1-4", "oc_chat"));
        asyncTasks.forEach(Runnable::run);

        verify(adapter).sendMessage(eq("oc_chat"), contains("wf-run1-4"));
        verify(adapter).sendMessage(eq("oc_chat"), contains("db down"));
    }

    @Test
    @DisplayName("wf- approval without a chat id skips the fallback message instead of throwing")
    void workflowApprovalWithoutChatIdIsSafe() {
        stubPending("wf-run1-5", null);
        when(workflowService.resolve(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("db down"));

        handler.handle(adapter, data("wf-run1-5", null));
        asyncTasks.forEach(Runnable::run);

        verify(adapter, never()).sendMessage(anyString(), anyString());
    }

    @Test
    @DisplayName("agent approval from a different clicker is rejected without injection")
    void agentApprovalRejectsNonRequester() {
        stubPending("p-9", "ou_requester");

        P2CardActionTriggerResponse resp = handler.handle(adapter, data("p-9", "oc_chat"));

        assertNotNull(resp);
        assertNotNull(resp.getCard());
        assertNotNull(resp.getToast(), "clicker must be told the click was not authorized");
        verify(adapter, never()).injectSyntheticMessage(any());
        assertEquals(0, asyncTasks.size());
    }

    // ------------------------------------------------------------------

    private PendingApproval stubPending(String pendingId, String userId) {
        PendingApproval p = pending(pendingId, userId);
        when(approvalService.getPending(pendingId)).thenReturn(Optional.of(p));
        return p;
    }

    private static PendingApproval pending(String pendingId, String userId) {
        PendingApproval p = new PendingApproval(pendingId,
                pendingId.startsWith("wf-") ? "workflow:run:run1" : "feishu:oc_chat",
                userId, "shell", "{}", "guard", "tool");
        p.setStatus("pending");
        return p;
    }

    private P2CardActionTriggerData data(String pendingId, String chatId) {
        P2CardActionTriggerData data = new P2CardActionTriggerData();
        CallBackAction action = new CallBackAction();
        action.setValue(buttonValue.encode(
                ToolGuardButtonValue.Action.APPROVE, pendingId, "shell", "high"));
        data.setAction(action);
        CallBackOperator operator = new CallBackOperator();
        operator.setOpenId("ou_clicker");
        data.setOperator(operator);
        CallBackContext context = new CallBackContext();
        context.setOpenMessageId("om_1");
        context.setOpenChatId(chatId);
        data.setContext(context);
        return data;
    }
}