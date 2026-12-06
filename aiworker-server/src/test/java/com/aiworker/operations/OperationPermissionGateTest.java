package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationPermissionGateTest {

    private final OperationDefinition adminOp = def("workflow.list", "admin");
    private final OperationDefinition viewerOp = def("requirement.list", "viewer");

    @Test
    void rbacDisabled_memberRoleAllowsAnyAuthenticatedUser() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        assertDoesNotThrow(() -> gate.check(caller("user"), viewerOp));
    }

    @Test
    void rbacDisabled_adminRoleRequiresGlobalAdmin() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(caller("user"), adminOp));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("operationId=workflow.list"));
        assertTrue(e.getMessage().contains("username=alice"));
        assertTrue(e.getMessage().contains("global administrator"));
    }

    @Test
    void rbacDisabled_globalAdminPassesAdminOperation() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        assertDoesNotThrow(() -> gate.check(caller("admin"), adminOp));
    }

    @Test
    void rbacEnabled_nonMemberDeniedWithActionableMessage() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        when(workspaces.hasPermissionCached(9L, 42L, "member")).thenReturn(false);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(caller("user"), def("requirement.delivery.sync", "member")));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("minRole=member"));
        assertTrue(e.getMessage().contains("workspaceId=9"));
        assertTrue(e.getMessage().contains("username=alice"));
    }

    @Test
    void rbacEnabled_memberPassesViewerOperation() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        when(workspaces.hasPermissionCached(9L, 42L, "viewer")).thenReturn(true);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        assertDoesNotThrow(() -> gate.check(caller("user"), viewerOp));
    }

    @Test
    void rbacEnabled_globalAdminBypassesMembership() {
        WorkspaceService workspaces = mock(WorkspaceService.class);
        OperationPermissionGate gate = new OperationPermissionGate(workspaces, true);
        assertDoesNotThrow(() -> gate.check(caller("admin"), adminOp));
        verifyNoInteractions(workspaces);
    }

    @Test
    void anonymousCallerRejected() {
        OperationPermissionGate gate = new OperationPermissionGate(mock(WorkspaceService.class), false);
        aiworkerException e = assertThrows(aiworkerException.class,
                () -> gate.check(new OperationCaller(9L, 0L, null, null, "rest", "127.0.0.1"), viewerOp));
        assertEquals(401, e.getCode());
        assertTrue(e.getMessage().contains("operationId=requirement.list"));
    }

    static OperationDefinition def(String id, String role) {
        return new OperationDefinition(id, id, "test", role, false, Map.of("type", "object"));
    }

    static OperationCaller caller(String globalRole) {
        return new OperationCaller(9L, 42L, "alice", globalRole, "rest", "127.0.0.1");
    }
}
