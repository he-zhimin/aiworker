package com.aiworker.agent.prompt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2-1：coordinator 提示词模板库资源存在且关键指令完整。
 *
 * <p>团队 lead / member 的 playbook 从 {@code prompts/coordinator/*.txt} 加载，
 * 让委派协议可脱离代码调优；这里守卫资源不丢失、关键规则不被误删。
 */
class CoordinatorPromptTemplateTest {

    @Test
    @DisplayName("lead playbook 模板存在且包含关键委派规则")
    void leadPlaybookIsPresent() {
        String p = PromptLoader.loadPrompt("coordinator/lead-playbook");

        assertFalse(p.isBlank());
        assertTrue(p.contains("Delegation workflow (mandatory)"));
        assertTrue(p.contains("through the board"));
        assertTrue(p.contains("blockedBy"));
        assertTrue(p.contains("Never assign a task to yourself"));
        assertTrue(p.contains("Delegation is NOT completion"));
    }

    @Test
    @DisplayName("member playbook 模板存在且包含执行/阻塞上报规则")
    void memberPlaybookIsPresent() {
        String p = PromptLoader.loadPrompt("coordinator/member-playbook");

        assertFalse(p.isBlank());
        assertTrue(p.contains("Working on assigned tasks"));
        assertTrue(p.contains("type=\"blocker\""));
        assertTrue(p.contains("team_tasks(action=\"progress\""));
    }
}