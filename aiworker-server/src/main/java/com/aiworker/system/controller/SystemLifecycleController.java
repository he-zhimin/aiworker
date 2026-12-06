package com.aiworker.system.controller;

import com.aiworker.audit.service.AuditEventService;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.system.model.SystemLifecycleEventEntity;
import com.aiworker.system.service.SystemLifecycleService;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Version / migration introspection and the operator lifecycle event ledger.
 * Reads are open to workspace viewers; migrations and the ledger are admin
 * only because they expose the deployment surface of the whole instance.
 */
@Tag(name = "System")
@RestController
@RequestMapping("/api/v1/system")
@RequiredArgsConstructor
public class SystemLifecycleController {

    private final SystemLifecycleService lifecycle;
    private final AuditEventService auditEventService;
    private final ObjectMapper objectMapper;

    @Operation(summary = "Application, schema and runner protocol versions")
    @GetMapping("/version")
    @RequireWorkspaceRole("viewer")
    public R<SystemLifecycleService.VersionInfo> version() {
        return R.ok(lifecycle.version());
    }

    @Operation(summary = "Flyway migration ledger")
    @GetMapping("/migrations")
    @RequireWorkspaceRole("admin")
    public R<List<SystemLifecycleService.MigrationEntry>> migrations() {
        return R.ok(lifecycle.migrations());
    }

    @Operation(summary = "Record an install/upgrade/rollback/migration event")
    @PostMapping("/lifecycle-events")
    @RequireWorkspaceRole("admin")
    public R<SystemLifecycleEventEntity> record(
            @RequestBody SystemLifecycleService.LifecycleEventRequest request) {
        SystemLifecycleEventEntity saved;
        try {
            saved = lifecycle.recordEvent(request);
        } catch (IllegalArgumentException e) {
            throw new aiworkerException(400, e.getMessage());
        }
        auditEventService.record("system.lifecycle.record", "SYSTEM_LIFECYCLE_EVENT",
                String.valueOf(saved.getId()), saved.getEventType(), detailJson(saved), null);
        return R.ok(saved);
    }

    @Operation(summary = "Recent lifecycle events, newest first (max 50)")
    @GetMapping("/lifecycle-events")
    @RequireWorkspaceRole("admin")
    public R<List<SystemLifecycleEventEntity>> recentEvents() {
        return R.ok(lifecycle.recentEvents());
    }

    private String detailJson(SystemLifecycleEventEntity saved) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("eventType", saved.getEventType());
        detail.put("fromVersion", saved.getFromVersion());
        detail.put("toVersion", saved.getToVersion());
        detail.put("status", saved.getStatus());
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (Exception e) {
            return null;
        }
    }
}
