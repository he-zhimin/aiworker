package com.aiworker.sop.guard;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import com.aiworker.sop.service.SopStateService;
import com.aiworker.tool.guard.model.GuardDecision;
import com.aiworker.tool.guard.model.GuardFinding;
import com.aiworker.tool.guard.model.ToolInvocationContext;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SopScopeGuardianTest {

    @Test
    @DisplayName("blocks a tool not allowed by the current node")
    void blocksOutOfScopeTool() {
        SopStateService stateService = mock(SopStateService.class);
        when(stateService.allowedToolNames("conv-1")).thenReturn(Set.of("order_lookup"));
        SopScopeGuardian guardian = new SopScopeGuardian(stateService);

        List<GuardFinding> findings = guardian.evaluate(context("order_cancel"));

        assertThat(findings).hasSize(1);
        assertThat(findings.get(0).decision()).isEqualTo(GuardDecision.BLOCK);
        assertThat(findings.get(0).toolName()).isEqualTo("order_cancel");
    }

    @Test
    @DisplayName("allows an in-scope tool and the SOP control surface")
    void allowsInScopeAndCore() {
        SopStateService stateService = mock(SopStateService.class);
        when(stateService.allowedToolNames("conv-1")).thenReturn(Set.of("order_lookup"));
        SopScopeGuardian guardian = new SopScopeGuardian(stateService);

        assertThat(guardian.evaluate(context("order_lookup"))).isEmpty();
        assertThat(guardian.evaluate(context("sop_advance"))).isEmpty();
    }

    @Test
    @DisplayName("null allowlist means no restriction")
    void nullAllowlist() {
        SopStateService stateService = mock(SopStateService.class);
        when(stateService.allowedToolNames("conv-1")).thenReturn(null);
        SopScopeGuardian guardian = new SopScopeGuardian(stateService);

        assertThat(guardian.evaluate(context("anything"))).isEmpty();
    }

    private ToolInvocationContext context(String tool) {
        return ToolInvocationContext.of(tool, "{}", "conv-1", "7");
    }
}