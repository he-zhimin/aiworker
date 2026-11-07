package com.aiworker.agent.delegation;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.aiworker.agent.delegation.repository.SubagentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SubagentPersistenceListener 落库断言测试（Mockito mock mapper）。
 *
 * <p>验证事件→实体的映射与 upsert 分支：start 插入；组终止时无行则 insert、
 * 有行则 update，且同 subagent_id 不产生重复行。
 */
@SuppressWarnings("unchecked")
class SubagentPersistenceListenerTest {

    private SubagentMapper mapper;
    private SubagentPersistenceListener listener;

    @BeforeEach
    void setUp() {
        mapper = mock(SubagentMapper.class);
        listener = new SubagentPersistenceListener(mapper);
    }

    @Test
    @DisplayName("start 事件插入子代理行")
    void startEventInsertsRow() {
        SubagentRegistry registry = new SubagentRegistry();
        String sid = registry.register("parent-conv", "child-conv", 42L, "do research", null);
        SubagentRegistry.SubagentRecord rec = registry.get(sid).orElseThrow();
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);

        listener.onStarted(new SubagentStartedEvent(rec));

        var captor = org.mockito.ArgumentCaptor.forClass(SubagentEntity.class);
        verify(mapper).insert(captor.capture());
        SubagentEntity e = captor.getValue();
        assertEquals(sid, e.getSubagentId());
        assertEquals("parent-conv", e.getParentConversationId());
        assertEquals("child-conv", e.getChildConversationId());
        assertEquals(42L, e.getAgentId());
        assertEquals("do research", e.getGoal());
        assertEquals("running", e.getStatus());
        assertEquals(1, e.getDepth());
        assertEquals("parent-conv", e.getRootConversationId());
    }

    @Test
    @DisplayName("terminated 事件无既有行时插入 status/ended_at")
    void terminatedEventInsertsWhenAbsent() {
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);

        listener.onTerminated(new SubagentTerminatedEvent("sa-new-1", "interrupted", null));

        var captor = org.mockito.ArgumentCaptor.forClass(SubagentEntity.class);
        verify(mapper).insert(captor.capture());
        assertEquals("sa-new-1", captor.getValue().getSubagentId());
        assertEquals("interrupted", captor.getValue().getStatus());
        assertEquals("completed".equals(captor.getValue().getStatus())
                || captor.getValue().getEndedAt() != null, true);
    }

    @Test
    @DisplayName("terminated 事件对已存在行做 update（同 subagent_id 不重复）")
    void terminatedEventUpdatesExistingRow() {
        String sid = "sa-for-update";
        SubagentEntity existing = new SubagentEntity();
        existing.setId(999L);
        existing.setSubagentId(sid);
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(existing);

        listener.onTerminated(new SubagentTerminatedEvent(sid, "completed", null));

        verify(mapper, never()).insert(any(SubagentEntity.class));
        verify(mapper).updateById(any(SubagentEntity.class));
    }

    @Test
    @DisplayName("超大 goal/result 在落库前被截断到列宽")
    void truncatesOversizedFields() {
        SubagentRegistry registry = new SubagentRegistry();
        String longGoal = "x".repeat(5000);
        String sid = registry.register("p", "c", null, longGoal, null);
        SubagentRegistry.SubagentRecord rec = registry.get(sid).orElseThrow();
        when(mapper.selectOne(any(Wrapper.class))).thenReturn(null);

        listener.onStarted(new SubagentStartedEvent(rec));

        var captor = org.mockito.ArgumentCaptor.forClass(SubagentEntity.class);
        verify(mapper).insert(captor.capture());
        assertTrue(captor.getValue().getGoal().length() <= 1024);
    }
}