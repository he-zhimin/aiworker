package com.aiworker.skill.runtime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SkillScriptExecutionServiceTimeoutTest {

    @Test
    void defaultsToThirty() {
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(null));
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(0L));
        assertEquals(30L, SkillScriptExecutionService.clampTimeout(-5L));
    }

    @Test
    void acceptsInRange() {
        assertEquals(1L, SkillScriptExecutionService.clampTimeout(1L));
        assertEquals(180L, SkillScriptExecutionService.clampTimeout(180L));
        assertEquals(600L, SkillScriptExecutionService.clampTimeout(600L));
    }

    @Test
    void capsAboveMax() {
        assertEquals(600L, SkillScriptExecutionService.clampTimeout(999L));
    }
}