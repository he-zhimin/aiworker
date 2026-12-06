package com.aiworker.notification;

import com.aiworker.notification.model.NotificationEntity;
import com.aiworker.notification.model.NotificationPreferenceEntity;
import com.aiworker.notification.repository.NotificationMapper;
import com.aiworker.notification.repository.NotificationPreferenceMapper;
import com.aiworker.notification.service.NotificationService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationServiceTest {

    private NotificationMapper notifications;
    private NotificationPreferenceMapper preferences;
    private NotificationService service;

    private final Instant now = Instant.parse("2026-12-03T08:00:00Z");

    @BeforeEach
    void setUp() {
        notifications = mock(NotificationMapper.class);
        preferences = mock(NotificationPreferenceMapper.class);
        service = new NotificationService(notifications, preferences, Clock.fixed(now, ZoneOffset.UTC), 30);
    }

    @Test
    void publishesNewNotificationWithRetentionExpiry() {
        when(notifications.selectOne(any())).thenReturn(null);

        boolean written = service.publish(message("workflow_run_failed"));

        assertTrue(written);
        ArgumentCaptor<NotificationEntity> captor = ArgumentCaptor.forClass(NotificationEntity.class);
        verify(notifications).insert(captor.capture());
        NotificationEntity row = captor.getValue();
        assertEquals("unread", row.getStatus());
        assertEquals("run-failed:9", row.getDedupeKey());
        assertEquals(now.plusSeconds(30 * 86400L), row.getExpiresAt());
        assertEquals(7L, row.getUserId());
    }

    @Test
    void dedupeRefreshesExistingRowBackToUnread() {
        NotificationEntity existing = row(55L, "read");
        existing.setReadAt(now.minusSeconds(60));
        when(notifications.selectOne(any())).thenReturn(existing);
        when(notifications.update((NotificationEntity) isNull(), any())).thenReturn(1);

        boolean written = service.publish(message("workflow_run_failed"));

        assertTrue(written);
        verify(notifications, never()).insert(any(NotificationEntity.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<NotificationEntity>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(notifications).update((NotificationEntity) isNull(), captor.capture());
        String sql = captor.getValue().getSqlSet();
        assertTrue(sql.contains("status"), sql);
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue("unread"));
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(null));
    }

    @Test
    void mutedCategoryIsNotPersisted() {
        NotificationPreferenceEntity pref = new NotificationPreferenceEntity();
        pref.setMuted(1);
        pref.setDigestMode("immediate");
        when(preferences.selectOne(any())).thenReturn(pref);

        boolean written = service.publish(message("workflow_run_failed"));

        assertFalse(written);
        verify(notifications, never()).insert(any(NotificationEntity.class));
        verify(notifications, never()).update((NotificationEntity) isNull(), any());
    }

    @Test
    void digestOffIsNotPersisted() {
        NotificationPreferenceEntity pref = new NotificationPreferenceEntity();
        pref.setMuted(0);
        pref.setDigestMode("off");
        when(preferences.selectOne(any())).thenReturn(pref);

        assertFalse(service.publish(message("workflow_run_failed")));
        verify(notifications, never()).insert(any(NotificationEntity.class));
    }

    @Test
    void listClampsLimitAndSkipsBlankStatus() {
        when(notifications.selectList(any())).thenReturn(List.of(row(1L, "unread")));

        List<NotificationEntity> rows = service.list(3L, 7L, " ", 500, 0);

        assertEquals(1, rows.size());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<NotificationEntity>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(notifications).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertFalse(sql.contains("status ="), sql);
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(3L));
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(7L));
    }

    @Test
    void markReadIsScopedToUserAndWorkspace() {
        when(notifications.update((NotificationEntity) isNull(), any())).thenReturn(1);

        int updated = service.markRead(3L, 7L, 55L);

        assertEquals(1, updated);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<NotificationEntity>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(notifications).update((NotificationEntity) isNull(), captor.capture());
        captor.getValue().getSqlSet();
        captor.getValue().getSqlSegment();
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(3L));
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(7L));
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue("read"));
    }

    @Test
    void savePreferenceUpsertsAndRejectsUnknownDigest() {
        when(preferences.selectOne(any())).thenReturn(null);

        NotificationPreferenceEntity saved = service.savePreference(3L, 7L, "workflow", true, "daily");

        ArgumentCaptor<NotificationPreferenceEntity> captor =
                ArgumentCaptor.forClass(NotificationPreferenceEntity.class);
        verify(preferences).insert(captor.capture());
        assertEquals(1, captor.getValue().getMuted());
        assertEquals("daily", captor.getValue().getDigestMode());
        assertEquals("workflow", saved.getCategory());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.savePreference(3L, 7L, "workflow", false, "weekly"));
        assertTrue(error.getMessage().contains("weekly"), error.getMessage());
    }

    @Test
    void purgeExpiredDeletesPastRows() {
        when(notifications.delete(any())).thenReturn(4);

        assertEquals(4, service.purgeExpired());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<NotificationEntity>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(notifications).delete(captor.capture());
        captor.getValue().getSqlSegment();
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(now));
    }

    @Test
    void unreadCountQueriesStatus() {
        when(notifications.selectCount(any())).thenReturn(6L);

        assertEquals(6L, service.unreadCount(3L, 7L));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<NotificationEntity>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(notifications).selectCount(captor.capture());
        captor.getValue().getSqlSegment();
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue("unread"));
    }

    @Test
    void expiredDedupeRowIsReinserted() {
        NotificationEntity existing = row(55L, "read");
        existing.setExpiresAt(now.minusSeconds(1));
        when(notifications.selectOne(any())).thenReturn(existing);

        assertTrue(service.publish(message("workflow_run_failed")));
        verify(notifications, never()).update((NotificationEntity) isNull(), any());
        verify(notifications).deleteById(55L);
        verify(notifications).insert(any(NotificationEntity.class));
    }

    private NotificationService.NotificationMessage message(String category) {
        return new NotificationService.NotificationMessage(3L, 7L, category, "error",
                "Run failed", "run 9 failed", "workflow_run", "9", "run-failed:9");
    }

    private static NotificationEntity row(long id, String status) {
        NotificationEntity row = new NotificationEntity();
        row.setId(id);
        row.setWorkspaceId(3L);
        row.setUserId(7L);
        row.setStatus(status);
        row.setDedupeKey("run-failed:9");
        return row;
    }
}
