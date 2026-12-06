package com.aiworker.channel.web;

import com.aiworker.channel.web.repository.ChatEventEntity;
import com.aiworker.channel.web.repository.ChatEventMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The event store is an opt-in, off-the-hot-path persistence layer. These
 * tests pin the contract the SSE tracker relies on: disabled = zero DB work,
 * enabled = batched async insert, bounded failure behavior, and seq-ordered
 * reload for cross-node replay.
 */
class ChatEventStoreTest {

    private ChatEventMapper mapper;
    private ChatEventStore store;

    @BeforeEach
    void setUp() {
        mapper = mock(ChatEventMapper.class);
        store = new ChatEventStore(mapper, true, 24, 256);
        store.autoStartWriter = false; // deterministic flush in tests
    }

    @Test
    @DisplayName("disabled store performs no inserts and returns no replay events")
    void disabledStoreIsInert() {
        ChatEventStore off = new ChatEventStore(mapper, false, 24, 256);
        off.autoStartWriter = false;

        off.append("c1", 1, "content_delta", "{}");
        assertEquals(0, off.flush());
        verify(mapper, never()).insert(any(ChatEventEntity.class));
        assertTrue(off.loadAfter("c1", 0, 100).isEmpty());
    }

    @Test
    @DisplayName("append + flush persists rows with the original seq/name/payload")
    void flushPersistsQueuedRows() {
        store.append("c1", 1, "content_delta", "{\"delta\":\"a\"}");
        store.append("c1", 2, "done", "{\"status\":\"completed\"}");

        assertEquals(2, store.flush());
        ArgumentCaptor<ChatEventEntity> rows = ArgumentCaptor.forClass(ChatEventEntity.class);
        verify(mapper, times(2)).insert(rows.capture());

        ChatEventEntity first = rows.getAllValues().get(0);
        assertEquals("c1", first.getConversationId());
        assertEquals(1L, first.getSeq());
        assertEquals("content_delta", first.getEventName());
        assertEquals("{\"delta\":\"a\"}", first.getPayload());
        assertTrue(first.getCreatedAt() != null);
    }

    @Test
    @DisplayName("null payload is stored as an empty JSON object")
    void nullPayloadBecomesEmptyJson() {
        store.append("c1", 1, "done", null);
        store.flush();

        ArgumentCaptor<ChatEventEntity> row = ArgumentCaptor.forClass(ChatEventEntity.class);
        verify(mapper).insert(row.capture());
        assertEquals("{}", row.getValue().getPayload());
    }

    @Test
    @DisplayName("loadAfter maps rows to StoredEvent in DB order")
    void loadAfterMapsRows() {
        ChatEventEntity row = new ChatEventEntity();
        row.setConversationId("c1");
        row.setSeq(7L);
        row.setEventName("content_delta");
        row.setPayload("{\"delta\":\"x\"}");
        when(mapper.selectList(any())).thenReturn(List.of(row));

        List<ChatEventStore.StoredEvent> events = store.loadAfter("c1", 5, 100);

        assertEquals(1, events.size());
        assertEquals(7L, events.get(0).seq());
        assertEquals("content_delta", events.get(0).name());
        assertEquals("{\"delta\":\"x\"}", events.get(0).json());
    }

    @Test
    @DisplayName("DB failure during flush is swallowed — streaming must never break")
    void insertFailureIsSwallowed() {
        when(mapper.insert(any(ChatEventEntity.class))).thenThrow(new RuntimeException("db down"));
        store.append("c1", 1, "content_delta", "{}");

        assertEquals(0, store.flush());
        assertTrue(store.isEnabled(), "store stays enabled; failures are logged, not fatal");
    }

    @Test
    @DisplayName("shutdown stops accepting new events")
    void shutdownDisablesAppends() {
        store.shutdown();
        assertFalse(store.isEnabled());
    }
}