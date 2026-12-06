package com.aiworker.channel.web;

import com.aiworker.channel.web.repository.ChatEventEntity;
import com.aiworker.channel.web.repository.ChatEventMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P4.1 SSE 事件落库：验证 V195 建表、MyBatis 映射、seq 续传查询与保留期清理。
 *
 * <p>随机内存库是项目测试约定，避免命中本地漂移的 Flyway 历史。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:chat_event_${random.uuid};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.ai.dashscope.api-key=test-key",
        "spring.main.web-application-type=none",
        "aiworker.jwt.secret=chat-event-it-secret-0123456789",
        "aiworker.stream.event-store.enabled=true"
})
class ChatEventStoreDbTest {

    @Autowired
    private ChatEventMapper mapper;

    private ChatEventStore store;

    @BeforeEach
    void setUp() {
        mapper.delete(null);
        store = new ChatEventStore(mapper, true, 24, 256);
        store.autoStartWriter = false;
    }

    @Test
    @DisplayName("flush → loadAfter resumes strictly after lastEventId")
    void appendAndReloadBySeq() {
        store.append("conv-1", 3, "content_delta", "{\"delta\":\"a\"}");
        store.append("conv-1", 4, "content_delta", "{\"delta\":\"b\"}");
        store.append("conv-1", 5, "done", "{\"status\":\"completed\"}");
        assertEquals(3, store.flush());

        List<ChatEventStore.StoredEvent> after3 = store.loadAfter("conv-1", 3, 100);
        assertEquals(2, after3.size());
        assertEquals(4L, after3.get(0).seq());
        assertEquals("done", after3.get(1).name());

        assertEquals(3, store.loadAfter("conv-1", 0, 100).size());
        assertEquals(0, store.loadAfter("conv-1", 5, 100).size());
        assertEquals(0, store.loadAfter("conv-other", 0, 100).size());
    }

    @Test
    @DisplayName("cleanup deletes only rows older than the retention window")
    void cleanupDeletesOnlyExpired() {
        ChatEventEntity old = row("conv-old", 1, LocalDateTime.now().minusHours(25));
        ChatEventEntity fresh = row("conv-fresh", 1, LocalDateTime.now().minusMinutes(5));
        mapper.insert(old);
        mapper.insert(fresh);

        store.cleanupExpired();

        assertEquals(0, store.loadAfter("conv-old", 0, 10).size());
        assertEquals(1, store.loadAfter("conv-fresh", 0, 10).size());
    }

    private static ChatEventEntity row(String conversationId, long seq, LocalDateTime createdAt) {
        ChatEventEntity e = new ChatEventEntity();
        e.setConversationId(conversationId);
        e.setSeq(seq);
        e.setEventName("content_delta");
        e.setPayload("{}");
        e.setCreatedAt(createdAt);
        return e;
    }
}