package com.aiworker.system;

import com.aiworker.runner.RunnerProtocolVersion;
import com.aiworker.system.model.SystemLifecycleEventEntity;
import com.aiworker.system.repository.SystemLifecycleEventMapper;
import com.aiworker.system.service.SystemLifecycleService;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SystemLifecycleServiceTest {

    private SystemLifecycleEventMapper events;
    private SystemLifecycleService service;

    @BeforeEach
    void setUp() {
        events = mock(SystemLifecycleEventMapper.class);
        service = new SystemLifecycleService(events, provider(null), "2.1.0-SNAPSHOT");
    }

    @Test
    void recordsValidEventWithCreateTime() {
        SystemLifecycleService.LifecycleEventRequest request = new SystemLifecycleService.LifecycleEventRequest(
                "upgrade", "2.0.0", "2.1.0", "succeeded", "rolling upgrade");

        SystemLifecycleEventEntity saved = service.recordEvent(request);

        ArgumentCaptor<SystemLifecycleEventEntity> captor =
                ArgumentCaptor.forClass(SystemLifecycleEventEntity.class);
        verify(events).insert(captor.capture());
        SystemLifecycleEventEntity row = captor.getValue();
        assertEquals("upgrade", row.getEventType());
        assertEquals("2.0.0", row.getFromVersion());
        assertEquals("2.1.0", row.getToVersion());
        assertEquals("succeeded", row.getStatus());
        assertEquals("rolling upgrade", row.getNote());
        assertEquals(row.getId(), saved.getId());
        assertTrue(row.getCreateTime() != null);
    }

    @Test
    void acceptsEveryDeclaredEventType() {
        for (String type : List.of("install", "upgrade", "rollback", "migration")) {
            service.recordEvent(new SystemLifecycleService.LifecycleEventRequest(
                    type, null, "2.1.0", "succeeded", null));
        }
        verify(events, org.mockito.Mockito.times(4)).insert(any(SystemLifecycleEventEntity.class));
    }

    @Test
    void rejectsUnknownEventTypeWithActualValue() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.recordEvent(new SystemLifecycleService.LifecycleEventRequest(
                        "downgrade", null, "2.1.0", "succeeded", null)));

        assertTrue(error.getMessage().contains("downgrade"), error.getMessage());
        assertTrue(error.getMessage().contains("install"), error.getMessage());
        verify(events, never()).insert(any(SystemLifecycleEventEntity.class));
    }

    @Test
    void rejectsMissingVersionsAndStatus() {
        assertThrows(IllegalArgumentException.class, () -> service.recordEvent(
                new SystemLifecycleService.LifecycleEventRequest("upgrade", null, " ", "succeeded", null)));
        assertThrows(IllegalArgumentException.class, () -> service.recordEvent(
                new SystemLifecycleService.LifecycleEventRequest("upgrade", null, "2.1.0", null, null)));
        verify(events, never()).insert(any(SystemLifecycleEventEntity.class));
    }

    @Test
    void versionDegradesWithoutFlyway() {
        SystemLifecycleService.VersionInfo info = service.version();

        assertEquals("2.1.0-SNAPSHOT", info.appVersion());
        assertEquals("unknown", info.schemaVersion());
        assertEquals(System.getProperty("java.version"), info.javaVersion());
        assertEquals(List.copyOf(RunnerProtocolVersion.SUPPORTED), info.runnerProtocolVersions());
    }

    @Test
    void migrationsEmptyWithoutFlyway() {
        assertTrue(service.migrations().isEmpty());
    }

    @Test
    void migrationsMapFlywayInfo() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        MigrationInfo info = mock(MigrationInfo.class);
        when(flyway.info()).thenReturn(infoService);
        when(infoService.all()).thenReturn(new MigrationInfo[]{info});
        when(info.getVersion()).thenReturn(org.flywaydb.core.api.MigrationVersion.fromVersion("221"));
        when(info.getDescription()).thenReturn("notification governance");
        when(info.getState()).thenReturn(MigrationState.SUCCESS);
        when(info.getInstalledOn()).thenReturn(java.util.Date.from(Instant.parse("2026-12-03T00:00:00Z")));
        service = new SystemLifecycleService(events, provider(flyway), "2.1.0-SNAPSHOT");

        List<SystemLifecycleService.MigrationEntry> migrations = service.migrations();

        assertEquals(1, migrations.size());
        assertEquals("221", migrations.get(0).version());
        assertEquals("notification governance", migrations.get(0).description());
        assertEquals("SUCCESS", migrations.get(0).state());
        assertTrue(migrations.get(0).installedOn() != null);
        assertEquals("221", service.version().schemaVersion());
    }

    @Test
    void recentEventsLimitsToFiftyNewestFirst() {
        when(events.selectList(any())).thenReturn(List.of(new SystemLifecycleEventEntity()));

        assertEquals(1, service.recentEvents().size());
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<SystemLifecycleEventEntity>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(events).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.toUpperCase().contains("ORDER BY"), sql);
        assertTrue(sql.toUpperCase().contains("LIMIT 50"), sql);
    }

    private static ObjectProvider<Flyway> provider(Flyway flyway) {
        return new ObjectProvider<>() {
            @Override public Flyway getObject(Object... args) { return flyway; }
            @Override public Flyway getIfAvailable() { return flyway; }
            @Override public Flyway getIfUnique() { return flyway; }
            @Override public Flyway getObject() {
                if (flyway == null) throw new java.util.NoSuchElementException();
                return flyway;
            }
        };
    }
}
