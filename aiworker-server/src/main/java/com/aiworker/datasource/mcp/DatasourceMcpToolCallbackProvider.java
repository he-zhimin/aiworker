package com.aiworker.datasource.mcp;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.stereotype.Component;
import com.aiworker.datasource.model.DatasourceEntity;
import com.aiworker.datasource.repository.DatasourceMapper;
import com.aiworker.tool.builtin.DatasourceTool;
import com.aiworker.tool.builtin.SqlQueryTool;
import com.aiworker.tool.mcp.model.McpServerEntity;
import com.aiworker.tool.mcp.repository.McpServerMapper;
import com.aiworker.tool.mcp.runtime.McpToolNameResolver;

import java.util.ArrayList;
import java.util.List;

/**
 * Exposes every enabled datasource MCP row as three in-process tool callbacks.
 *
 * <p>The callbacks are deliberately scoped: {@code datasourceId} is captured
 * from the row and never appears in the model-visible input schema, so an
 * agent bound to datasource A cannot reach datasource B even by crafting
 * arguments. Tool names use the same {@link McpToolNameResolver} prefix as
 * external MCP tools, so the picker, binding table and runtime agree.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DatasourceMcpToolCallbackProvider implements ToolCallbackProvider {

    private final McpServerMapper mcpServerMapper;
    private final DatasourceMapper datasourceMapper;
    private final DatasourceTool datasourceTool;
    private final SqlQueryTool sqlQueryTool;

    @Override
    public ToolCallback[] getToolCallbacks() {
        try {
            List<McpServerEntity> servers = mcpServerMapper.selectList(
                    new LambdaQueryWrapper<McpServerEntity>()
                            .eq(McpServerEntity::getServerType, McpServerEntity.SERVER_TYPE_DATASOURCE)
                            .eq(McpServerEntity::getEnabled, true)
                            .orderByAsc(McpServerEntity::getId));
            List<ToolCallback> callbacks = new ArrayList<>(servers.size() * 3);
            for (McpServerEntity server : servers) {
                if (server.getId() == null || server.getDatasourceId() == null) {
                    continue;
                }
                DatasourceEntity datasource = datasourceMapper.selectById(server.getDatasourceId());
                // Fail closed: a disabled/deleted datasource must not stay
                // reachable through a stale MCP row.
                if (datasource == null || !Boolean.TRUE.equals(datasource.getEnabled())) {
                    continue;
                }
                for (DatasourceMcpTools.ToolSpec spec : DatasourceMcpTools.specs(datasource.getName())) {
                    callbacks.add(buildCallback(server, spec, datasource.getId()));
                }
            }
            if (!callbacks.isEmpty()) {
                log.debug("DatasourceMcpToolCallbackProvider providing {} tools from {} datasource MCP servers",
                        callbacks.size(), servers.size());
            }
            return callbacks.toArray(new ToolCallback[0]);
        } catch (Exception e) {
            log.warn("Failed to build datasource MCP tool callbacks: {}", e.getMessage());
            return new ToolCallback[0];
        }
    }

    private ToolCallback buildCallback(McpServerEntity server,
                                       DatasourceMcpTools.ToolSpec spec,
                                       Long datasourceId) {
        String name = McpToolNameResolver.prefixedName(server.getId(), spec.name());
        return switch (spec.name()) {
            case DatasourceMcpTools.LIST_TABLES -> FunctionToolCallback
                    .builder(name, (ListTablesInput in) ->
                            listTables(datasourceId, in == null ? null : in.tableName()))
                    .description(spec.description())
                    .inputType(ListTablesInput.class)
                    .build();
            case DatasourceMcpTools.DESCRIBE_TABLE -> FunctionToolCallback
                    .builder(name, (DescribeTableInput in) ->
                            describeTable(datasourceId, in == null ? null : in.tableName()))
                    .description(spec.description())
                    .inputType(DescribeTableInput.class)
                    .build();
            case DatasourceMcpTools.EXECUTE_SQL -> FunctionToolCallback
                    .builder(name, (ExecuteSqlInput in) ->
                            executeSql(datasourceId, in == null ? null : in.sql()))
                    .description(spec.description())
                    .inputType(ExecuteSqlInput.class)
                    .build();
            default -> throw new IllegalArgumentException("Unknown datasource tool: " + spec.name());
        };
    }

    private String listTables(Long datasourceId, String tableName) {
        try {
            return datasourceTool.listTables(datasourceId, tableName);
        } catch (Exception e) {
            return error(e);
        }
    }

    private String describeTable(Long datasourceId, String tableName) {
        try {
            return datasourceTool.describeTable(datasourceId, tableName);
        } catch (Exception e) {
            return error(e);
        }
    }

    private String executeSql(Long datasourceId, String sql) {
        if (sql == null || sql.isBlank()) {
            return error("sql 不能为空");
        }
        return sqlQueryTool.execute_sql(datasourceId, sql);
    }

    private static String error(Exception e) {
        return error(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
    }

    private static String error(String message) {
        return JSONUtil.toJsonStr(new JSONObject().set("error", message));
    }

    public record ListTablesInput(
            @JsonPropertyDescription("可选：表名子串过滤，避免结果过大被截断")
            @JsonProperty(required = false) String tableName) {}

    public record DescribeTableInput(
            @JsonPropertyDescription("表名（必填）")
            @JsonProperty(required = true) String tableName) {}

    public record ExecuteSqlInput(
            @JsonPropertyDescription("只读 SELECT 语句；系统自动加 LIMIT 500，写操作会被拒绝")
            @JsonProperty(required = true) String sql) {}
}
