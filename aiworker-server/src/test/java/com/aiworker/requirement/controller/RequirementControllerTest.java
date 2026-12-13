package com.aiworker.requirement.controller;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AgentScopeGuard;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.requirement.RequirementDeliveryService;
import com.aiworker.requirement.RequirementService;
import com.aiworker.requirement.model.RequirementEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RequirementControllerTest {

    @Mock RequirementService requirements;
    @Mock RequirementDeliveryService deliveries;
    @Mock AgentScopeGuard guard;

    @InjectMocks RequirementController controller;

    @Test
    void createPassesActorAndWorkspaceToService() {
        when(guard.currentUser()).thenReturn(user(7L, "user"));
        when(requirements.create(eq(99L), eq(7L), any())).thenReturn(requirement(1L, 99L, 7L));

        R<RequirementEntity> response = controller.create(
                new RequirementController.CreateBody("T", null, null, null, null, null, null, null), 99L);

        assertEquals(200, response.getCode());
        assertEquals(1L, response.getData().getId());
        verify(requirements).create(eq(99L), eq(7L), any());
    }

    @Test
    void crossWorkspaceGetIsNotFound() {
        when(requirements.require(100L, 1L))
                .thenThrow(new aiworkerException(404, "requirement not found: requirementId=1, workspaceId=100"));

        aiworkerException error = assertThrows(aiworkerException.class, () -> controller.get(1L, 100L));
        assertEquals(404, error.getCode());
        assertTrue(error.getMessage().contains("workspaceId=100"));
    }

    @Test
    void nonOwnerMutationIsForbidden() {
        when(guard.currentUser()).thenReturn(user(8L, "user"));
        doThrow(new aiworkerException(403, "not requirement owner: requirementId=1, ownerId=7, actorId=8"))
                .when(requirements).requireManage(any(), eq(8L), eq(false));

        aiworkerException error = assertThrows(aiworkerException.class, () -> controller.cancel(1L, 99L));
        assertEquals(403, error.getCode());
    }

    @Test
    void adminCanManageOtherOwnersRequirements() {
        when(guard.currentUser()).thenReturn(user(8L, "admin"));
        when(requirements.require(99L, 1L)).thenReturn(requirement(1L, 99L, 7L));
        when(requirements.cancel(99L, 1L, 8L, true)).thenReturn(requirement(1L, 99L, 7L));

        R<RequirementEntity> response = controller.cancel(1L, 99L);

        assertEquals(200, response.getCode());
        verify(requirements).requireManage(any(), eq(8L), eq(true));
    }

    @Test
    void importIssueUsesCurrentUserAsOwner() {
        when(guard.currentUser()).thenReturn(user(7L, "user"));
        when(requirements.importIssue(eq(99L), any())).thenReturn(requirement(2L, 99L, 7L));

        R<RequirementEntity> response = controller.importIssue(
                new RequirementController.IssueBody("github", "octo/repo#42", null, "Fix", null), 99L);

        assertEquals(2L, response.getData().getId());
        verify(requirements).importIssue(99L,
                new RequirementService.IssueImport("github", "octo/repo#42", null, "Fix", null, 7L));
    }

    private static UserEntity user(long id, String role) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setRole(role);
        user.setUsername("u" + id);
        return user;
    }

    private static RequirementEntity requirement(long id, long workspaceId, long ownerId) {
        RequirementEntity requirement = new RequirementEntity();
        requirement.setId(id);
        requirement.setWorkspaceId(workspaceId);
        requirement.setOwnerId(ownerId);
        requirement.setStatus("open");
        return requirement;
    }
}
