package com.aiworker.system.service;

import com.aiworker.runner.RunnerProtocolVersion;
import com.aiworker.system.model.SystemLifecycleEventEntity;
import com.aiworker.system.repository.SystemLifecycleEventMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Version/migration introspection plus the operator-facing lifecycle event
 * ledger. Flyway is optional: without it the version endpoint reports
 * {@code schemaVersion=unknown} and the migration list is empty instead of
 * failing startup or the request.
 */
@Service
public class SystemLifecycleService {

    static final Set<String> EVENT_TYPES = Set.of("install", "upgrade", "rollback", "migration");
    static final int RECENT_LIMIT = 50;

    private final SystemLifecycleEventMapper events;
    private final ObjectProvider<Flyway> flyway;
    private final String appVersion;

    public SystemLifecycleService(SystemLifecycleEventMapper events,
                                  ObjectProvider<Flyway> flyway,
                                  @Value("${aiworker.version:unknown}") String appVersion) {
        this.events = events;
        this.flyway = flyway;
        this.appVersion = appVersion;
    }

    public record VersionInfo(String appVersion, String schemaVersion,
                              List<Integer> runnerProtocolVersions, String javaVersion) {
    }

    public record MigrationEntry(String version, String description, String state, String installedOn) {
    }

    public record LifecycleEventRequest(String eventType, String fromVersion, String toVersion,
                                        String status, String note) {
    }

    public VersionInfo version() {
        return new VersionInfo(appVersion, schemaVersion(),
                List.copyOf(new TreeSet<>(RunnerProtocolVersion.SUPPORTED)),
                System.getProperty("java.version"));
    }

    public List<MigrationEntry> migrations() {
        Flyway instance = flyway.getIfAvailable();
        if (instance == null) {
            return List.of();
        }
        MigrationInfo[] all = instance.info().all();
        if (all == null) {
            return List.of();
        }
        List<MigrationEntry> entries = new ArrayList<>(all.length);
        for (MigrationInfo info : all) {
            if (info == null) continue;
            Date installedOn = info.getInstalledOn();
            entries.add(new MigrationEntry(
                    info.getVersion() == null ? "" : info.getVersion().getVersion(),
                    info.getDescription(),
                    info.getState() == null ? "" : info.getState().name(),
                    installedOn == null ? null : Instant.ofEpochMilli(installedOn.getTime()).toString()));
        }
        return entries;
    }

    public SystemLifecycleEventEntity recordEvent(LifecycleEventRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("lifecycle event body is required");
        }
        String type = request.eventType() == null ? "" : request.eventType().trim().toLowerCase();
        if (!EVENT_TYPES.contains(type)) {
            throw new IllegalArgumentException("eventType must be one of " + new TreeSet<>(EVENT_TYPES)
                    + ": value=" + request.eventType());
        }
        if (request.toVersion() == null || request.toVersion().isBlank()) {
            throw new IllegalArgumentException("toVersion is required: eventType=" + type);
        }
        if (request.status() == null || request.status().isBlank()) {
            throw new IllegalArgumentException("status is required: eventType=" + type
                    + ", toVersion=" + request.toVersion());
        }
        SystemLifecycleEventEntity row = new SystemLifecycleEventEntity();
        row.setEventType(type);
        row.setFromVersion(blankToNull(request.fromVersion()));
        row.setToVersion(request.toVersion().trim());
        row.setStatus(request.status().trim());
        row.setNote(blankToNull(request.note()));
        row.setOperator(operator());
        row.setCreateTime(Instant.now());
        events.insert(row);
        return row;
    }

    public List<SystemLifecycleEventEntity> recentEvents() {
        return events.selectList(new QueryWrapper<SystemLifecycleEventEntity>()
                .orderByDesc("create_time")
                .orderByDesc("id")
                .last("LIMIT " + RECENT_LIMIT));
    }

    private String schemaVersion() {
        String latest = null;
        for (MigrationEntry entry : migrations()) {
            if (!MigrationState.SUCCESS.name().equals(entry.state()) || entry.version().isBlank()) {
                continue;
            }
            if (latest == null || compareVersions(entry.version(), latest) > 0) {
                latest = entry.version();
            }
        }
        return latest == null ? "unknown" : latest;
    }

    private static int compareVersions(String left, String right) {
        try {
            return Long.compare(Long.parseLong(left), Long.parseLong(right));
        } catch (NumberFormatException e) {
            return left.compareTo(right);
        }
    }

    private static String operator() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return "system";
        }
        return auth.getName();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
