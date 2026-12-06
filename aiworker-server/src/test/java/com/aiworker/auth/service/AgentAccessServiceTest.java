package com.aiworker.auth.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.aiworker.auth.model.UserAgentAccessEntity;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.repository.UserAgentAccessMapper;
import com.aiworker.auth.repository.UserMapper;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentAccessServiceTest {

    @Mock private UserMapper userMapper;
    @Mock private UserAgentAccessMapper accessMapper;
    @Mock private AuthUserCache userCache;

    private AgentAccessService service;

    @BeforeEach
    void setUp() {
        service = new AgentAccessService(userMapper, accessMapper, userCache);
    }

    @Test
    @DisplayName("admin 永远可见全部员工")
    void adminSeesEverything() {
        UserEntity admin = user("admin", "assigned");

        assertTrue(service.canAccess(admin, 42L));
        assertNull(service.visibleAgentIds(admin));
    }

    @Test
    @DisplayName("agent_scope=all 或未设置时可访问全部员工")
    void allScopeIsUnrestricted() {
        UserEntity all = user("user", "all");
        UserEntity legacy = user("user", null);
        legacy.setAgentScope(null);

        assertTrue(service.canAccess(all, 42L));
        assertNull(service.visibleAgentIds(all));
        assertTrue(service.canAccess(legacy, 42L));
        assertNull(service.visibleAgentIds(legacy));
    }

    @Test
    @DisplayName("assigned 只能访问映射表中的员工")
    void assignedScopeOnlyMappedAgents() {
        UserEntity assigned = user("user", "assigned");
        UserAgentAccessEntity row = new UserAgentAccessEntity();
        row.setUserId(assigned.getId());
        row.setAgentId(7L);
        when(accessMapper.selectList(any())).thenReturn(List.of(row));
        when(accessMapper.selectCount(any())).thenReturn(1L);

        assertTrue(service.canAccess(assigned, 7L));
        assertEquals(Set.of(7L), service.visibleAgentIds(assigned));
    }

    @Test
    @DisplayName("未知 agent_scope 按 assigned 处理（fail-closed）")
    void unknownScopeFailsClosed() {
        UserEntity broken = user("user", "restricted");
        UserEntity blank = user("user", "");

        assertFalse(service.canAccess(broken, 42L));
        assertEquals(Set.of(), service.visibleAgentIds(broken));
        assertFalse(service.canAccess(blank, 42L));
        assertEquals(Set.of(), service.visibleAgentIds(blank));
    }

    private UserEntity user(String role, String scope) {
        UserEntity user = new UserEntity();
        user.setId(1L);
        user.setUsername("u");
        user.setRole(role);
        user.setAgentScope(scope);
        return user;
    }
}