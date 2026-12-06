package com.aiworker.tool.guard;

import com.aiworker.agent.context.ChatOrigin;
import com.aiworker.agent.context.ChatOriginHolder;
import com.aiworker.approval.ApprovalWorkflowService;
import com.aiworker.approval.PendingApproval;
import com.aiworker.approval.event.ApprovalResolutionEvent;
import com.aiworker.approval.grant.AutoApproveAuditLogger;
import com.aiworker.approval.grant.AutoGrantSafetyFloor;
import com.aiworker.approval.grant.WorkspaceLookupCache;
import com.aiworker.approval.grant.entity.ApprovalGrant;
import com.aiworker.approval.grant.entity.ApprovalResolutionLog;
import com.aiworker.approval.grant.listener.ApprovalResolutionLogListener;
import com.aiworker.approval.grant.repository.ApprovalGrantMapper;
import com.aiworker.approval.grant.repository.ApprovalResolutionLogMapper;
import com.aiworker.approval.grant.service.ApprovalGrantResolver;
import com.aiworker.common.observability.TraceContext;
import com.aiworker.tool.guard.model.GuardDecision;
import com.aiworker.tool.guard.model.GuardEvaluation;
import com.aiworker.tool.guard.model.GuardSeverity;
import com.aiworker.tool.guard.model.ToolInvocationContext;
import com.aiworker.tool.guard.repository.ToolGuardAuditLogMapper;
import com.aiworker.tool.guard.service.ToolGuardAuditService;
import com.aiworker.tool.guard.service.ToolGuardConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ToolSecurityProvenanceTest {

    @Mock ToolGuardAuditLogMapper auditMapper;
    @Mock ToolGuardConfigService configService;
    @Mock ApprovalGrantMapper grantMapper;
    @Mock ApprovalResolutionLogMapper resolutionMapper;
    @Mock AutoGrantSafetyFloor safetyFloor;
    @Mock AutoApproveAuditLogger auditLogger;
    @Mock WorkspaceLookupCache workspaceLookupCache;

    @InjectMocks ToolGuardAuditService auditService;

    @Test
    void originSurvivesWitherUpdatesAndLegacyDeserializationShape() {
        ChatOrigin origin = ChatOrigin.web("conv-1", "user-1", 9L, "/workspace/9")
                .withUserMessageId(123456789012345678L)
                .withRunId("run-1")
                .withAgent(7L)
                .withWorkspace(9L, "/workspace/9");
        assertThat(origin.userMessageId()).isEqualTo(123456789012345678L);
        assertThat(origin.runId()).isEqualTo("run-1");
        assertThat(new ChatOrigin(null, "conv", "", null, null, null, null, false,
                null, null, null, null, null).runId()).isNull();
    }

    @Test
    void guardAuditCarriesExactTriggerAndToolCallIdentifiers() {
        when(configService.isAuditEnabled()).thenReturn(true);
        when(configService.getAuditMinSeverity()).thenReturn(GuardSeverity.INFO);
        ToolInvocationContext context = ToolInvocationContext.of(
                "read_file", Map.of(), "{}", "conv-1", "7", "web", "user-1", 9L,
                123L, "run-1", "trace-1", "call-1");
        auditService.record(context, GuardEvaluation.allow("read_file"), "pending-1");

        ArgumentCaptor<com.aiworker.tool.guard.model.ToolGuardAuditLogEntity> captor =
                ArgumentCaptor.forClass(com.aiworker.tool.guard.model.ToolGuardAuditLogEntity.class);
        verify(auditMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserMessageId()).isEqualTo(123L);
        assertThat(captor.getValue().getRunId()).isEqualTo("run-1");
        assertThat(captor.getValue().getTraceId()).isEqualTo("trace-1");
        assertThat(captor.getValue().getToolCallId()).isEqualTo("call-1");
    }

    @Test
    void manualResolutionCarriesProvenanceWithoutChangingDecisionSource() {
        when(workspaceLookupCache.resolveByConversation("conv-1")).thenReturn(9L);
        ApprovalResolutionLogListener listener = new ApprovalResolutionLogListener(
                resolutionMapper, workspaceLookupCache);
        PendingApproval pending = new PendingApproval("pending-1", "conv-1", "user-1",
                "read_file", "{}", "review", "file");
        pending.setUserMessageId(123L);
        pending.setRunId("run-1");
        pending.setTraceId("trace-1");
        pending.setToolCallId("call-1");
        listener.onApprovalResolved(new ApprovalResolutionEvent(
                pending.getPendingId(), pending.getConversationId(), "7", pending.getUserId(),
                pending.getToolName(), pending.getToolArguments(), "LOW", null,
                "USER_MANUAL", null, null, pending.getUserMessageId(), pending.getRunId(),
                pending.getTraceId(), pending.getToolCallId()));

        ArgumentCaptor<ApprovalResolutionLog> captor = ArgumentCaptor.forClass(ApprovalResolutionLog.class);
        verify(resolutionMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserMessageId()).isEqualTo(123L);
        assertThat(captor.getValue().getRunId()).isEqualTo("run-1");
        assertThat(captor.getValue().getTraceId()).isEqualTo("trace-1");
        assertThat(captor.getValue().getToolCallId()).isEqualTo("call-1");
        assertThat(captor.getValue().getDecisionSource()).isEqualTo("USER_MANUAL");
    }

    @Test
    void legacyGuardApprovalCarriesCurrentExecutionProvenance() {
        ApprovalWorkflowService workflow = mock(ApprovalWorkflowService.class);
        ChatOrigin origin = ChatOrigin.web("conv-legacy", "user-legacy", 9L, null)
                .withUserMessageId(123L).withRunId("run-legacy");
        ChatOriginHolder.set(origin);
        TraceContext.set("trace-legacy");
        when(workflow.createPending(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn("pending-legacy");
        try {
            ToolExecutionGuardHelper.handleToolApprovalLegacy(
                    new AssistantMessage.ToolCall("call-legacy", "function", "write_file", "{}"),
                    "write_file", "{}", ToolGuardResult.needsApproval("review", null),
                    "conv-legacy", "7", "user-legacy", workflow, null,
                    new java.util.ArrayList<>(), List.of());

            verify(workflow).createPending(eq("conv-legacy"), eq("user-legacy"), eq("write_file"),
                    eq("{}"), eq("review"), org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.anyString(), eq("7"), isNull(), same(origin),
                    eq("trace-legacy"), eq("call-legacy"));
        } finally {
            ChatOriginHolder.clear();
            TraceContext.clear();
        }
    }

    @Test
    void autoGrantResolutionUsesOriginalInvocationProvenance() {
        when(safetyFloor.evaluate(any())).thenReturn(AutoGrantSafetyFloor.SafetyFloorMatch.pass());
        ApprovalGrant grant = new ApprovalGrant();
        grant.setId(55L);
        when(grantMapper.findFirstMatching(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(grant);
        ApprovalGrantResolver resolver = new ApprovalGrantResolver(
                grantMapper, resolutionMapper, safetyFloor, auditLogger);
        ToolInvocationContext context = ToolInvocationContext.of(
                "read_file", Map.of(), "{}", "conv-1", "7", "web", "user-1", 9L,
                123L, "run-1", "trace-1", "call-1");
        GuardEvaluation evaluation = new GuardEvaluation("read_file", List.of(),
                GuardSeverity.LOW, GuardDecision.NEEDS_APPROVAL, "review");

        assertThat(resolver.tryAutoApprove(context, evaluation).isApproved()).isTrue();
        ArgumentCaptor<ApprovalResolutionLog> captor = ArgumentCaptor.forClass(ApprovalResolutionLog.class);
        verify(resolutionMapper).insert(captor.capture());
        assertThat(captor.getValue().getUserMessageId()).isEqualTo(123L);
        assertThat(captor.getValue().getRunId()).isEqualTo("run-1");
        assertThat(captor.getValue().getTraceId()).isEqualTo("trace-1");
        assertThat(captor.getValue().getToolCallId()).isEqualTo("call-1");
    }
}
