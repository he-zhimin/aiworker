package com.aiworker.datasource.mcp;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import com.aiworker.datasource.model.DatasourceEntity;
import com.aiworker.datasource.repository.DatasourceMapper;
import com.aiworker.tool.mcp.event.McpServerChangedEvent;
import com.aiworker.tool.mcp.event.McpServerRemovedEvent;
import com.aiworker.tool.mcp.model.McpServerEntity;
import com.aiworker.tool.mcp.repository.McpServerMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Keeps one internal MCP server row in sync with every datasource.
 *
 * <p>Each row is the per-employee access unit: binding a row grants that
 * agent exactly one database. Rows are {@code transport=internal},
 * {@code builtin=true}, {@code exclusive_binding=true} and carry the three
 * tool specs from {@link DatasourceMcpTools}. They are managed here, never
 * through the MCP admin API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DatasourceMcpSyncService {

    private static final int CONNECT_TIMEOUT_SECONDS = 30;
    private static final int READ_TIMEOUT_SECONDS = 60;

    private final DatasourceMapper datasourceMapper;
    private final McpServerMapper mcpServerMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** Full reconciliation — called once after startup. */
    public void syncAll() {
        List<DatasourceEntity> datasources = datasourceMapper.selectList(
                new LambdaQueryWrapper<DatasourceEntity>().orderByAsc(DatasourceEntity::getId));
        Set<Long> liveIds = datasources.stream()
                .map(DatasourceEntity::getId)
                .collect(Collectors.toSet());

        boolean changed = false;
        for (DatasourceEntity ds : datasources) {
            changed |= upsert(ds);
        }

        List<McpServerEntity> managed = listManaged();
        for (McpServerEntity row : managed) {
            if (row.getDatasourceId() == null || !liveIds.contains(row.getDatasourceId())) {
                mcpServerMapper.deleteById(row.getId());
                eventPublisher.publishEvent(new McpServerRemovedEvent(row.getId(), row.getName()));
                changed = true;
                log.info("Datasource MCP row removed (datasource gone): serverId={}, datasourceId={}",
                        row.getId(), row.getDatasourceId());
            }
        }
        if (changed) {
            publishChanged("datasource-mcp-synced");
        }
    }

    /** Incremental sync after a datasource create/update/toggle/delete. */
    public void syncDatasource(Long datasourceId) {
        if (datasourceId == null) return;
        DatasourceEntity ds = datasourceMapper.selectById(datasourceId);
        boolean changed;
        if (ds == null) {
            McpServerEntity row = findByDatasourceId(datasourceId);
            if (row == null) {
                return;
            }
            mcpServerMapper.deleteById(row.getId());
            eventPublisher.publishEvent(new McpServerRemovedEvent(row.getId(), row.getName()));
            changed = true;
        } else {
            changed = upsert(ds);
        }
        if (changed) {
            publishChanged("datasource-mcp-synced:" + datasourceId);
        }
    }

    private boolean upsert(DatasourceEntity ds) {
        McpServerEntity existing = findByDatasourceId(ds.getId());
        String name = buildName(ds);
        String description = buildDescription(ds);
        boolean enabled = ds.getEnabled() == null || Boolean.TRUE.equals(ds.getEnabled());
        String status = enabled ? "connected" : "disconnected";
        int toolCount = DatasourceMcpTools.specs(ds.getName()).size();
        String cacheJson = DatasourceMcpTools.cacheJson(ds.getName());
        LocalDateTime now = LocalDateTime.now();

        if (existing == null) {
            McpServerEntity row = new McpServerEntity();
            row.setName(name);
            row.setDescription(description);
            row.setTransport(McpServerEntity.TRANSPORT_INTERNAL);
            row.setServerType(McpServerEntity.SERVER_TYPE_DATASOURCE);
            row.setDatasourceId(ds.getId());
            row.setExclusiveBinding(true);
            row.setBuiltin(true);
            row.setEnabled(enabled);
            row.setConnectTimeoutSeconds(CONNECT_TIMEOUT_SECONDS);
            row.setReadTimeoutSeconds(READ_TIMEOUT_SECONDS);
            row.setLastStatus(status);
            row.setLastError(null);
            row.setLastConnectedTime(enabled ? now : null);
            row.setToolCount(toolCount);
            row.setToolsCacheJson(cacheJson);
            row.setToolsCacheUpdatedAt(now);
            row.setCreateTime(now);
            row.setUpdateTime(now);
            row.setDeleted(0);
            mcpServerMapper.insert(row);
            log.info("Datasource MCP row created: datasource={} serverId={}", ds.getId(), row.getId());
            return true;
        }

        boolean changed = !Objects.equals(existing.getName(), name)
                || !Objects.equals(existing.getDescription(), description)
                || !Boolean.valueOf(enabled).equals(existing.getEnabled())
                || !Objects.equals(existing.getLastStatus(), status)
                || !Objects.equals(existing.getToolCount(), toolCount)
                || !Objects.equals(existing.getToolsCacheJson(), cacheJson)
                || !Boolean.TRUE.equals(existing.getExclusiveBinding())
                || !Boolean.TRUE.equals(existing.getBuiltin())
                || !Objects.equals(existing.getServerType(), McpServerEntity.SERVER_TYPE_DATASOURCE)
                || !Objects.equals(existing.getTransport(), McpServerEntity.TRANSPORT_INTERNAL);
        if (!changed) {
            return false;
        }
        existing.setName(name);
        existing.setDescription(description);
        existing.setTransport(McpServerEntity.TRANSPORT_INTERNAL);
        existing.setServerType(McpServerEntity.SERVER_TYPE_DATASOURCE);
        existing.setDatasourceId(ds.getId());
        existing.setExclusiveBinding(true);
        existing.setBuiltin(true);
        existing.setEnabled(enabled);
        existing.setLastStatus(status);
        existing.setLastError(null);
        existing.setToolCount(toolCount);
        existing.setToolsCacheJson(cacheJson);
        existing.setToolsCacheUpdatedAt(now);
        if (enabled && existing.getLastConnectedTime() == null) {
            existing.setLastConnectedTime(now);
        }
        existing.setUpdateTime(now);
        mcpServerMapper.updateById(existing);
        log.info("Datasource MCP row updated: datasource={} serverId={} enabled={}",
                ds.getId(), existing.getId(), enabled);
        return true;
    }

    private McpServerEntity findByDatasourceId(Long datasourceId) {
        List<McpServerEntity> rows = mcpServerMapper.selectList(
                new LambdaQueryWrapper<McpServerEntity>()
                        .eq(McpServerEntity::getServerType, McpServerEntity.SERVER_TYPE_DATASOURCE)
                        .eq(McpServerEntity::getDatasourceId, datasourceId));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<McpServerEntity> listManaged() {
        return mcpServerMapper.selectList(new LambdaQueryWrapper<McpServerEntity>()
                .eq(McpServerEntity::getServerType, McpServerEntity.SERVER_TYPE_DATASOURCE));
    }

    private void publishChanged(String reason) {
        eventPublisher.publishEvent(new McpServerChangedEvent(reason));
    }

    private String buildName(DatasourceEntity ds) {
        String label = ds.getName() == null || ds.getName().isBlank()
                ? String.valueOf(ds.getId()) : ds.getName();
        String name = "数据源 · " + label;
        return name.length() <= 128 ? name : name.substring(0, 128);
    }

    private String buildDescription(DatasourceEntity ds) {
        StringBuilder meta = new StringBuilder("只读数据源");
        if (ds.getDbType() != null && !ds.getDbType().isBlank()) {
            meta.append(" · ").append(ds.getDbType());
        }
        if (ds.getDatabaseName() != null && !ds.getDatabaseName().isBlank()) {
            meta.append(" / ").append(ds.getDatabaseName());
        }
        String own = ds.getDescription();
        return own == null || own.isBlank() ? meta.toString() : own + "（" + meta + "）";
    }
}
