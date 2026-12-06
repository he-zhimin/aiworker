package com.aiworker.workspace.conversation.controller;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AgentAccessService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.channel.web.ChatStreamTracker;
import com.aiworker.common.result.R;
import com.aiworker.workspace.conversation.ConversationService;
import com.aiworker.workspace.conversation.model.MessageEntity;
import com.aiworker.workspace.conversation.vo.MessageVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/**
 * 游标分页契约：两个方向都多取一条判断 hasMore，不再全表 COUNT；
 * nextCursor 是当前页最旧消息 id，前端作为下一次 beforeId。
 */
@ExtendWith(MockitoExtension.class)
class ConversationControllerPagingTest {

    private static final String CID = "conv_paging_1";

    @Mock private ConversationService conversationService;
    @Mock private ChatStreamTracker streamTracker;
    @Mock private AuthService authService;
    @Mock private AgentAccessService agentAccessService;

    private ConversationController controller;

    @BeforeEach
    void setUp() {
        controller = new ConversationController(conversationService, streamTracker, authService, agentAccessService);
        when(conversationService.conversationExists(CID)).thenReturn(true);
        when(conversationService.isConversationOwner(CID, "anonymous")).thenReturn(true);
        when(authService.findByUsername("anonymous")).thenReturn(new UserEntity());
        org.mockito.Mockito.lenient().when(conversationService.toMessageViews(any()))
                .thenAnswer(inv -> ((List<MessageEntity>) inv.getArgument(0)).stream()
                        .map(m -> MessageVO.from(m, List.of(), m.getContent()))
                        .toList());
    }

    private static MessageEntity message(long id) {
        MessageEntity m = new MessageEntity();
        m.setId(id);
        m.setConversationId(CID);
        m.setRole(id % 2 == 0 ? "assistant" : "user");
        m.setContent("m" + id);
        m.setStatus("completed");
        m.setCreateTime(LocalDateTime.of(2026, 1, 1, 0, 0).plusSeconds(id));
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(Object response) {
        return (Map<String, Object>) ((R<?>) response).getData();
    }

    @Test
    void initialPageFetchesLimitPlusOneAndReturnsNextCursor() {
        List<MessageEntity> rows = new ArrayList<>(List.of(message(101), message(102), message(103)));
        when(conversationService.listRecentMessages(CID, 3)).thenReturn(rows);

        Map<String, Object> data = body(controller.listMessages(CID, null, 2, null));

        assertEquals(2, ((List<MessageVO>) data.get("messages")).size());
        assertEquals(true, data.get("hasMore"));
        // 裁掉最旧的一条（101），游标指向保留页最旧消息
        assertEquals(102L, data.get("nextCursor"));
    }

    @Test
    void fullPageWithoutExtraRowHasNoNextCursor() {
        when(conversationService.listRecentMessages(CID, 3))
                .thenReturn(List.of(message(101), message(102)));

        Map<String, Object> data = body(controller.listMessages(CID, null, 2, null));

        assertEquals(2, ((List<MessageVO>) data.get("messages")).size());
        assertEquals(false, data.get("hasMore"));
        assertNull(data.get("nextCursor"));
    }

    @Test
    void beforeIdPageUsesCursorAndTrimsOldest() {
        when(conversationService.listMessagesBefore(CID, 500L, 3))
                .thenReturn(List.of(message(201), message(202), message(203)));

        Map<String, Object> data = body(controller.listMessages(CID, 500L, 2, null));

        assertEquals(2, ((List<MessageVO>) data.get("messages")).size());
        assertEquals(true, data.get("hasMore"));
        assertEquals(202L, data.get("nextCursor"));
    }

    @Test
    void legacyCallWithoutLimitStillReturnsAllMessages() {
        when(conversationService.listMessageViews(CID))
                .thenReturn(List.of(MessageVO.from(message(1), List.of(), "m1")));

        R<?> res = controller.listMessages(CID, null, null, null);

        assertInstanceOf(List.class, res.getData());
    }
}