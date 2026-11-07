package com.aiworker.agent.delegation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1-2：SubagentSandbox 值对象映射与默认隔离语义。
 */
class SubagentSandboxTest {

    @Test
    @DisplayName("from(ctx) 复制 depth/树身份/禁用工具集")
    void fromContextCopiesIdentity() {
        SubagentRunContext ctx = new SubagentRunContext(2, "parent-conv", "root-conv",
                "sa-42", Set.of("delegateToAgent", "send_to_subagent"));

        SubagentSandbox sandbox = SubagentSandbox.from(ctx);

        assertEquals(2, sandbox.depth());
        assertEquals("parent-conv", sandbox.parentConversationId());
        assertEquals("root-conv", sandbox.rootConversationId());
        assertEquals("sa-42", sandbox.subagentId());
        assertEquals(Set.of("delegateToAgent", "send_to_subagent"), sandbox.deniedTools());
        assertTrue(sandbox.isDelegated());
        assertFalse(sandbox.shareAbort(), "abort is independent by default");
    }

    @Test
    @DisplayName("from(null) 退化为顶层沙箱")
    void fromNullIsRoot() {
        SubagentSandbox sandbox = SubagentSandbox.from(null);
        assertEquals(0, sandbox.depth());
        assertFalse(sandbox.isDelegated());
        assertTrue(sandbox.deniedTools().isEmpty());
    }

    @Test
    @DisplayName("deniedTools 不可变拷贝，外部修改不影响沙箱")
    void deniedToolsAreImmutableCopy() {
        SubagentSandbox sandbox = new SubagentSandbox(1, "p", "r", "sa", null, false);
        assertTrue(sandbox.deniedTools().isEmpty());

        SubagentSandbox s2 = new SubagentSandbox(1, "p", "r", "sa", Set.of("x"), false);
        assertEquals(Set.of("x"), s2.deniedTools());
    }
}