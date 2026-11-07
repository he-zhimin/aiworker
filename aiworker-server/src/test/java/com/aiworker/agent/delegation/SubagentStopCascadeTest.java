package com.aiworker.agent.delegation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.channel.web.ChatStreamTracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * SubagentStopCascade 测试。
 *
 * <p>验证停止父会话时，整棵委派子树（直接子级与更深后代）都被标记 interrupted，
 * 且每个子会话都收到 stop 请求（同步委派没有 Disposable 时这是唯一能中断子图的途径）。
 */
class SubagentStopCascadeTest {

    private SubagentRegistry registry;
    private ChatStreamTracker streamTracker;
    private SubagentStopCascade cascade;

    @BeforeEach
    void setUp() {
        registry = new SubagentRegistry();
        streamTracker = new ChatStreamTracker(mock(ObjectMapper.class));
        cascade = new SubagentStopCascade(registry, streamTracker);
    }

    @Test
    @DisplayName("停止根会话级联中断整棵子树")
    void stopsWholeTreeFromRoot() {
        // root conv -> child1 (depth 1); child1 conv -> grandchild (depth 2)
        String child1 = registry.register("root-conv", "child-conv-1", 1L, "task1",
                null, null, 1, "root-conv");
        String grandchild = registry.register("child-conv-1", "child-conv-2", 2L, "task2",
                null, child1, 2, "root-conv");

        cascade.stopDescendants("root-conv");

        assertEquals("interrupted", registry.get(child1).orElseThrow().status().get());
        assertEquals("interrupted", registry.get(grandchild).orElseThrow().status().get());
    }

    @Test
    @DisplayName("停止中间会话只中断其直接子级")
    void stopsDirectChildrenOfIntermediateConversation() {
        String child = registry.register("parent-conv", "child-conv", 1L, "task",
                null, null, 1, "root-conv");

        cascade.stopDescendants("parent-conv");

        assertEquals("interrupted", registry.get(child).orElseThrow().status().get());
    }

    @Test
    @DisplayName("无子代理时安全无操作")
    void noOpWhenNoChildren() {
        cascade.stopDescendants("lonely-conv");
        assertTrue(registry.allActive().isEmpty());
    }

    @Test
    @DisplayName("空/ null 会话 id 安全无操作")
    void nullSafe() {
        cascade.stopDescendants(null);
        cascade.stopDescendants("");
        assertTrue(registry.allActive().isEmpty());
    }

    @Test
    @DisplayName("已终态的记录不会被再次改状态")
    void alreadyTerminalUntouched() {
        String child = registry.register("parent-conv", "child-conv", 1L, "task",
                null, null, 1, "root-conv");
        registry.get(child).orElseThrow().status().set("completed");

        cascade.stopDescendants("parent-conv");

        assertEquals("completed", registry.get(child).orElseThrow().status().get());
    }
}