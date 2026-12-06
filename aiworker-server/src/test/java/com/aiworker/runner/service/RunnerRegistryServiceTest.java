package com.aiworker.runner.service;

import com.aiworker.runner.RunnerProtocolMismatchException;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.repository.WorkflowRunnerMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RunnerRegistryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-03T10:00:00Z");

    @Mock WorkflowRunnerMapper runners;

    private RunnerRegistryService service() {
        return new RunnerRegistryService(runners, Clock.fixed(NOW, ZoneOffset.UTC), 60);
    }

    @Test
    void registerReturnsPlaintextTokenOnceAndStoresOnlyItsHash() {
        doAnswer(invocation -> {
            WorkflowRunnerEntity entity = invocation.getArgument(0);
            entity.setId(41L);
            return 1;
        }).when(runners).insert(any(WorkflowRunnerEntity.class));

        var registration = service().register(7L, 9L, "builder-1", "1.4.0", 1, "[\"shell\"]");

        assertEquals(41L, registration.runnerId());
        assertTrue(registration.token().startsWith(RunnerRegistryService.TOKEN_PREFIX));
        assertEquals(60, registration.leaseSeconds());

        ArgumentCaptor<WorkflowRunnerEntity> captor = ArgumentCaptor.forClass(WorkflowRunnerEntity.class);
        verify(runners).insert(captor.capture());
        WorkflowRunnerEntity stored = captor.getValue();
        assertEquals(RunnerRegistryService.sha256(registration.token()), stored.getTokenHash());
        assertFalse(stored.getTokenHash().contains(registration.token()));
        assertEquals(RunnerRegistryService.STATUS_ACTIVE, stored.getStatus());
        assertEquals(1, stored.getProtocolVersion());
        assertEquals(7L, stored.getWorkspaceId());
        assertNull(stored.getLastHeartbeatAt());
    }

    @Test
    void unsupportedProtocolIsRejectedWithActualAndSupportedVersions() {
        RunnerProtocolMismatchException ex = assertThrows(RunnerProtocolMismatchException.class,
                () -> service().register(7L, 9L, "old-runner", "0.9.0", 2, null));

        assertTrue(ex.getMessage().contains("runnerProtocolVersion=2"), ex.getMessage());
        assertTrue(ex.getMessage().contains("supported=[1]"), ex.getMessage());
        verify(runners, org.mockito.Mockito.never()).insert(any(WorkflowRunnerEntity.class));
    }

    @Test
    void authenticateLooksUpByHashAndActiveStatus() {
        WorkflowRunnerEntity runner = new WorkflowRunnerEntity();
        runner.setId(3L);
        when(runners.selectOne(any())).thenReturn(runner);

        Optional<WorkflowRunnerEntity> found = service().authenticate("rnr_abc");

        assertTrue(found.isPresent());
        ArgumentCaptor<Wrapper<WorkflowRunnerEntity>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(runners).selectOne(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("token_hash"), sql);
        assertTrue(sql.contains("status"), sql);
    }

    @Test
    void blankOrForeignTokenNeverHitsTheDatabase() {
        assertTrue(service().authenticate(null).isEmpty());
        assertTrue(service().authenticate("bearer-token").isEmpty());
        verify(runners, org.mockito.Mockito.never()).selectOne(any());
    }

    @Test
    void heartbeatRejectsUnsupportedProtocol() {
        RunnerProtocolMismatchException ex = assertThrows(RunnerProtocolMismatchException.class,
                () -> service().heartbeat(3L, "0.9.0", 99));

        assertTrue(ex.getMessage().contains("heartbeat:3"), ex.getMessage());
        verify(runners, org.mockito.Mockito.never()).update((WorkflowRunnerEntity) isNull(), any());
    }

    @Test
    void heartbeatReturnsFalseWhenRunnerWasDisabled() {
        when(runners.update((WorkflowRunnerEntity) isNull(), any())).thenReturn(0);

        assertFalse(service().heartbeat(3L, "1.4.0", 1));
    }

    @Test
    void disableInAnotherWorkspaceIsNotFoundWithIds() {
        when(runners.update((WorkflowRunnerEntity) isNull(), any())).thenReturn(0);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service().disable(7L, 3L));

        assertTrue(ex.getMessage().contains("runnerId=3"), ex.getMessage());
        assertTrue(ex.getMessage().contains("workspaceId=7"), ex.getMessage());
    }
}
