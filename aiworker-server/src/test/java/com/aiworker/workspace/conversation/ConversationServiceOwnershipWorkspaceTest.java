package com.aiworker.workspace.conversation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import com.aiworker.agent.repository.AgentMapper;
import com.aiworker.approval.repository.ToolApprovalMapper;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.channel.repository.ChannelSessionMapper;
import com.aiworker.task.repository.AsyncTaskMapper;
import com.aiworker.workspace.conversation.model.ConversationEntity;
import com.aiworker.workspace.conversation.repository.ConversationMapper;
import com.aiworker.workspace.conversation.repository.MessageMapper;
import com.aiworker.workspace.core.service.WorkspaceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pin the authorization contract of
 * {@link ConversationService#isConversationOwner(String, String)}.
 *
 * <p>Deployment model: single-company, internal. The workspace is an
 * organizational grouping, <b>not</b> a human permission boundary — every
 * authenticated account may open shared (system-owned) conversations, while
 * another user's private conversation stays unreadable. The earlier #344
 * cross-workspace membership check was removed together with that boundary;
 * these tests lock in the current semantics so the relaxation is deliberate
 * and visibility is not re-tightened by accident.
 *
 * <p>Pure-Mockito (no Spring context) so the test stays fast and isolated.
 *
 * @author aiworker Team
 */
@ExtendWith(MockitoExtension.class)
class ConversationServiceOwnershipWorkspaceTest {

    private static final String SYSTEM_CONV = "cron:daily-report";
    private static final String ALICE_CONV = "alice-uuid-1";
    private static final String WEBCHAT_CONV = "webchat:testkey1:vA";
    private static final long WS_TENANT_A = 10L;
    private static final long WS_TENANT_B = 20L;
    private static final long ALICE_USER_ID = 1001L;
    private static final long BOB_USER_ID = 1002L;
    private static final long ADMIN_USER_ID = 1003L;

    @Mock private ConversationMapper conversationMapper;
    @Mock private MessageMapper messageMapper;
    @Mock private AgentMapper agentMapper;
    @Spy private ObjectMapper objectMapper = new ObjectMapper();
    @Mock private ToolApprovalMapper toolApprovalMapper;
    @Mock private AsyncTaskMapper asyncTaskMapper;
    @Mock private ChannelSessionMapper channelSessionMapper;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AuthService authService;
    @Mock private WorkspaceService workspaceService;

    @InjectMocks private ConversationService service;

    @BeforeEach
    void stubUsers() {
        // Lenient stubs — not every test needs both users (admin-only tests
        // would trip strict-stubbing otherwise).
        org.mockito.Mockito.lenient().when(authService.findByUsername("alice"))
                .thenReturn(user(ALICE_USER_ID, "user"));
        org.mockito.Mockito.lenient().when(authService.findByUsername("bob"))
                .thenReturn(user(BOB_USER_ID, "user"));
    }

    // ------------------------------------------------------------------
    // 1. Direct owner — always allowed
    // ------------------------------------------------------------------

    @Test
    @DisplayName("direct owner: allowed")
    void directOwnerShortCircuits() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));

        assertThat(service.isConversationOwner(ALICE_CONV, "alice")).isTrue();
    }

    // ------------------------------------------------------------------
    // 2. Shared (system-owned) conversations — readable by any account
    // ------------------------------------------------------------------

    @Test
    @DisplayName("system conv: another authenticated user in the same workspace passes")
    void systemConvSameWorkspaceMember() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(SYSTEM_CONV, "system", WS_TENANT_A));

        assertThat(service.isConversationOwner(SYSTEM_CONV, "alice")).isTrue();
    }

    @Test
    @DisplayName("system conv: workspace is not a permission boundary — cross-workspace user passes")
    void systemConvCrossWorkspaceAllowed() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(SYSTEM_CONV, "system", WS_TENANT_A));

        assertThat(service.isConversationOwner(SYSTEM_CONV, "bob")).isTrue();
    }

    @Test
    @DisplayName("private conv of another user in the same workspace: rejected")
    void otherUsersPrivateConvRejected() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));

        assertThat(service.isConversationOwner(ALICE_CONV, "bob")).isFalse();
    }

    // ------------------------------------------------------------------
    // 3. Global admin bypass
    // ------------------------------------------------------------------

    @Test
    @DisplayName("admin bypasses the shared/private distinction")
    void adminBypass() {
        when(authService.findByUsername("admin")).thenReturn(user(ADMIN_USER_ID, "admin"));
        when(conversationMapper.selectOne(any())).thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));

        assertThat(service.isConversationOwner(ALICE_CONV, "admin")).isTrue();
    }

    // ------------------------------------------------------------------
    // 4. Anonymous / permitAll reconnect — user lookup returns null
    // ------------------------------------------------------------------

    @Test
    @DisplayName("system conv + null user record (anonymous reconnect): legacy behavior preserved")
    void anonymousReconnectLegacyFallback() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(SYSTEM_CONV, "system", WS_TENANT_A));
        when(authService.findByUsername("anonymous")).thenReturn(null);

        assertThat(service.isConversationOwner(SYSTEM_CONV, "anonymous")).isTrue();
    }

    @Test
    @DisplayName("anonymous reconnect to a non-system conv: still rejected")
    void anonymousReconnectNonSystemConv() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));
        when(authService.findByUsername("anonymous")).thenReturn(null);

        assertThat(service.isConversationOwner(ALICE_CONV, "anonymous")).isFalse();
    }

    // ------------------------------------------------------------------
    // 5. Legacy rows without workspace_id — fall back to old logic
    // ------------------------------------------------------------------

    @Test
    @DisplayName("conv without workspace_id: legacy system-owner check")
    void legacyConvWithoutWorkspace() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(SYSTEM_CONV, "system", null));

        assertThat(service.isConversationOwner(SYSTEM_CONV, "bob")).isTrue();
    }

    // ------------------------------------------------------------------
    // 6. Webchat convs — already isolated; verify the relaxation doesn't open them
    // ------------------------------------------------------------------

    @Test
    @DisplayName("webchat conv: invisible to a JWT user")
    void webchatConvInvisibleToJwtUser() {
        when(conversationMapper.selectOne(any())).thenReturn(conv(WEBCHAT_CONV, "webchat:vA", WS_TENANT_A));

        // The conv is owned by "webchat:vA" — not "system" — so the final
        // OR-clause returns false.
        assertThat(service.isConversationOwner(WEBCHAT_CONV, "alice")).isFalse();
    }

    @Test
    @DisplayName("webchat conv: global admin can still reach it")
    void webchatConvAdminBypass() {
        when(authService.findByUsername("admin")).thenReturn(user(ADMIN_USER_ID, "admin"));
        when(conversationMapper.selectOne(any())).thenReturn(conv(WEBCHAT_CONV, "webchat:vA", WS_TENANT_A));

        assertThat(service.isConversationOwner(WEBCHAT_CONV, "admin")).isTrue();
    }

    // ------------------------------------------------------------------
    // 7. Edge cases
    // ------------------------------------------------------------------

    @Test
    @DisplayName("conversation not found: false")
    void notFound() {
        when(conversationMapper.selectOne(any())).thenReturn(null);

        assertThat(service.isConversationOwner("missing", "alice")).isFalse();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static UserEntity user(long id, String role) {
        UserEntity u = new UserEntity();
        u.setId(id);
        u.setRole(role);
        return u;
    }

    // ------------------------------------------------------------------
    // getOrCreateConversation cross-workspace defense (channel-scoping)
    // ------------------------------------------------------------------

    @Test
    @DisplayName("getOrCreate: existing row in another workspace → rejected, no insert")
    void getOrCreateCrossWorkspaceRejected() {
        // Channel scoping still refuses to write into another workspace's
        // conversation id even though reads are no longer workspace-gated.
        when(conversationMapper.selectOne(any()))
                .thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));

        assertThatThrownBy(() ->
                service.getOrCreateConversation(ALICE_CONV, 1L, "alice", WS_TENANT_B))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工作区");
        verify(conversationMapper, never()).insert(any(ConversationEntity.class));
    }

    @Test
    @DisplayName("getOrCreate: existing row in the same workspace → returned, no throw")
    void getOrCreateSameWorkspaceReturns() {
        when(conversationMapper.selectOne(any()))
                .thenReturn(conv(ALICE_CONV, "alice", WS_TENANT_A));

        ConversationEntity got =
                service.getOrCreateConversation(ALICE_CONV, 1L, "alice", WS_TENANT_A);

        assertThat(got.getConversationId()).isEqualTo(ALICE_CONV);
        verify(conversationMapper, never()).insert(any(ConversationEntity.class));
    }

    private static ConversationEntity conv(String conversationId, String username, Long workspaceId) {
        ConversationEntity c = new ConversationEntity();
        c.setConversationId(conversationId);
        c.setUsername(username);
        c.setWorkspaceId(workspaceId);
        return c;
    }
}