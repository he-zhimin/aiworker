package com.aiworker.auth.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.exception.aiworkerException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentScopeGuardTest {

    @Mock private AuthService authService;
    @Mock private AgentAccessService agentAccessService;

    private AgentScopeGuard guard;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        guard = new AgentScopeGuard(authService, agentAccessService);
        user = new UserEntity();
        user.setId(1L);
        user.setUsername("u");
        user.setRole("user");
        user.setAgentScope("assigned");

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("u", "", List.of()));
        when(authService.findByUsername("u")).thenReturn(user);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("受限账号只放行集合内的员工")
    void assignedAccountOnlySeesVisibleIds() {
        when(agentAccessService.visibleAgentIds(user)).thenReturn(Set.of(7L));
        when(agentAccessService.canAccess(user, 7L)).thenReturn(true);
        when(agentAccessService.canAccess(user, 8L)).thenReturn(false);

        assertTrue(guard.canSee(7L));
        assertFalse(guard.canSee(8L));
        guard.require(7L);
        assertThrows(aiworkerException.class, () -> guard.require(8L));
    }

    @Test
    @DisplayName("字符串形式的员工 ID 也走同一套校验")
    void stringRefUsesSameScope() {
        when(agentAccessService.visibleAgentIds(user)).thenReturn(Set.of(7L));

        assertTrue(guard.canSeeRef("7"));
        assertFalse(guard.canSeeRef("8"));
        assertFalse(guard.canSeeRef("not-a-number"));
        assertThrows(aiworkerException.class, () -> guard.requireRef("8"));
    }

    @Test
    @DisplayName("返回 null 表示不限制")
    void nullVisibleSetMeansUnrestricted() {
        when(agentAccessService.visibleAgentIds(user)).thenReturn(null);

        assertTrue(guard.canSee(999L));
        assertTrue(guard.canSeeRef("999"));
        assertEquals(null, guard.visibleAgentIds());
    }
}