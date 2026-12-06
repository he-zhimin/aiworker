package com.aiworker.notification.service;

import com.aiworker.notification.model.NotificationEntity;
import com.aiworker.notification.model.NotificationPreferenceEntity;
import com.aiworker.notification.repository.NotificationMapper;
import com.aiworker.notification.repository.NotificationPreferenceMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

/**
 * Persisted, per-user notification inbox. Dedupe keys collapse repeated
 * events into one row (refreshed and reset to unread), muted categories and
 * "off" digest preferences suppress writes, and every row carries an expiry
 * that a scheduled sweep enforces.
 */
@Service
public class NotificationService {

    public static final String STATUS_UNREAD = "unread";
    public static final String STATUS_READ = "read";
    public static final String STATUS_DISMISSED = "dismissed";
    public static final int MAX_LIMIT = 100;

    private static final Set<String> DIGEST_MODES = Set.of("immediate", "daily", "off");

    private final NotificationMapper notifications;
    private final NotificationPreferenceMapper preferences;
    private final Clock clock;
    private final int retentionDays;

    @Autowired
    public NotificationService(NotificationMapper notifications, NotificationPreferenceMapper preferences,
                               @Value("${aiworker.notification.retention-days:30}") int retentionDays) {
        this(notifications, preferences, Clock.systemUTC(), retentionDays);
    }

    public NotificationService(NotificationMapper notifications, NotificationPreferenceMapper preferences,
                               Clock clock, int retentionDays) {
        this.notifications = notifications;
        this.preferences = preferences;
        this.clock = clock;
        this.retentionDays = Math.max(1, retentionDays);
    }

    public record NotificationMessage(long workspaceId, long userId, String category, String severity,
                                      String title, String body, String resourceType, String resourceId,
                                      String dedupeKey) {
    }

    @Transactional
    public boolean publish(NotificationMessage message) {
        require(message.workspaceId() > 0, "workspaceId", message.workspaceId());
        require(message.userId() > 0, "userId", message.userId());
        requireText(message.category(), "category");
        requireText(message.title(), "title");
        requireText(message.dedupeKey(), "dedupeKey");
        if (suppressed(message.workspaceId(), message.userId(), message.category())) {
            return false;
        }
        Instant now = clock.instant();
        NotificationEntity existing = findByDedupe(message.workspaceId(), message.userId(), message.dedupeKey());
        if (existing != null && existing.getExpiresAt() != null && !existing.getExpiresAt().isAfter(now)) {
            notifications.deleteById(existing.getId());
            existing = null;
        }
        if (existing != null) {
            notifications.update(null, new UpdateWrapper<NotificationEntity>()
                    .eq("id", existing.getId())
                    .set("severity", message.severity())
                    .set("title", message.title())
                    .set("body", message.body())
                    .set("resource_type", message.resourceType())
                    .set("resource_id", message.resourceId())
                    .set("status", STATUS_UNREAD)
                    .set("read_at", null)
                    .set("create_time", now)
                    .set("expires_at", expiry(now))
                    .set("update_time", now));
            return true;
        }
        NotificationEntity row = new NotificationEntity();
        row.setWorkspaceId(message.workspaceId());
        row.setUserId(message.userId());
        row.setCategory(message.category());
        row.setSeverity(message.severity() == null || message.severity().isBlank() ? "info" : message.severity());
        row.setTitle(message.title());
        row.setBody(message.body());
        row.setResourceType(message.resourceType());
        row.setResourceId(message.resourceId());
        row.setDedupeKey(message.dedupeKey());
        row.setStatus(STATUS_UNREAD);
        row.setCreateTime(now);
        row.setExpiresAt(expiry(now));
        row.setUpdateTime(now);
        notifications.insert(row);
        return true;
    }

    public List<NotificationEntity> list(long workspaceId, long userId, String status, int limit, int offset) {
        int effective = Math.min(Math.max(limit, 1), MAX_LIMIT);
        int skip = Math.max(offset, 0);
        QueryWrapper<NotificationEntity> query = new QueryWrapper<NotificationEntity>()
                .eq("workspace_id", workspaceId)
                .eq("user_id", userId);
        if (status != null && !status.isBlank()) {
            query.eq("status", status);
        }
        query.orderByDesc("create_time").orderByDesc("id").last("LIMIT " + effective + " OFFSET " + skip);
        return notifications.selectList(query);
    }

    public long unreadCount(long workspaceId, long userId) {
        Long count = notifications.selectCount(new QueryWrapper<NotificationEntity>()
                .eq("workspace_id", workspaceId)
                .eq("user_id", userId)
                .eq("status", STATUS_UNREAD));
        return count == null ? 0L : count;
    }

    public int markRead(long workspaceId, long userId, long id) {
        return statusUpdate(workspaceId, userId, id, STATUS_READ);
    }

    public int dismiss(long workspaceId, long userId, long id) {
        return statusUpdate(workspaceId, userId, id, STATUS_DISMISSED);
    }

    public int markAllRead(long workspaceId, long userId) {
        Instant now = clock.instant();
        return notifications.update(null, new UpdateWrapper<NotificationEntity>()
                .eq("workspace_id", workspaceId)
                .eq("user_id", userId)
                .eq("status", STATUS_UNREAD)
                .set("status", STATUS_READ)
                .set("read_at", now)
                .set("update_time", now));
    }

    public NotificationPreferenceEntity savePreference(long workspaceId, long userId, String category,
                                                       boolean muted, String digestMode) {
        requireText(category, "category");
        String mode = digestMode == null || digestMode.isBlank() ? "immediate" : digestMode.trim();
        if (!DIGEST_MODES.contains(mode)) {
            throw new IllegalArgumentException("digestMode must be one of immediate/daily/off: value="
                    + mode + ", workspaceId=" + workspaceId + ", userId=" + userId);
        }
        Instant now = clock.instant();
        NotificationPreferenceEntity existing = preferences.selectOne(new QueryWrapper<NotificationPreferenceEntity>()
                .eq("workspace_id", workspaceId).eq("user_id", userId).eq("category", category));
        if (existing != null) {
            preferences.update(null, new UpdateWrapper<NotificationPreferenceEntity>()
                    .eq("id", existing.getId())
                    .set("muted", muted ? 1 : 0)
                    .set("digest_mode", mode)
                    .set("update_time", now));
            existing.setMuted(muted ? 1 : 0);
            existing.setDigestMode(mode);
            return existing;
        }
        NotificationPreferenceEntity row = new NotificationPreferenceEntity();
        row.setWorkspaceId(workspaceId);
        row.setUserId(userId);
        row.setCategory(category);
        row.setMuted(muted ? 1 : 0);
        row.setDigestMode(mode);
        row.setCreateTime(now);
        row.setUpdateTime(now);
        preferences.insert(row);
        return row;
    }

    public List<NotificationPreferenceEntity> preferences(long workspaceId, long userId) {
        return preferences.selectList(new QueryWrapper<NotificationPreferenceEntity>()
                .eq("workspace_id", workspaceId).eq("user_id", userId).orderByAsc("category"));
    }

    public int purgeExpired() {
        return notifications.delete(new QueryWrapper<NotificationEntity>()
                .lt("expires_at", clock.instant()));
    }

    @Scheduled(fixedDelayString = "${aiworker.notification.retention-interval-ms:3600000}",
            initialDelayString = "${aiworker.notification.retention-initial-delay-ms:600000}")
    public void scheduledPurge() {
        purgeExpired();
    }

    private boolean suppressed(long workspaceId, long userId, String category) {
        NotificationPreferenceEntity pref = preferences.selectOne(new QueryWrapper<NotificationPreferenceEntity>()
                .eq("workspace_id", workspaceId).eq("user_id", userId).eq("category", category));
        if (pref == null) return false;
        if (pref.getMuted() != null && pref.getMuted() != 0) return true;
        return "off".equals(pref.getDigestMode());
    }

    private NotificationEntity findByDedupe(long workspaceId, long userId, String dedupeKey) {
        return notifications.selectOne(new QueryWrapper<NotificationEntity>()
                .eq("workspace_id", workspaceId)
                .eq("user_id", userId)
                .eq("dedupe_key", dedupeKey));
    }

    private int statusUpdate(long workspaceId, long userId, long id, String status) {
        Instant now = clock.instant();
        UpdateWrapper<NotificationEntity> update = new UpdateWrapper<NotificationEntity>()
                .eq("id", id)
                .eq("workspace_id", workspaceId)
                .eq("user_id", userId)
                .set("status", status)
                .set("update_time", now);
        if (STATUS_READ.equals(status)) {
            update.set("read_at", now);
        }
        return notifications.update(null, update);
    }

    private Instant expiry(Instant now) {
        return now.plus(retentionDays, ChronoUnit.DAYS);
    }

    private static void require(boolean condition, String field, Object value) {
        if (!condition) {
            throw new IllegalArgumentException(field + " must be positive: " + field + "=" + value);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
