-- V201: datasource-as-MCP.
--
-- Each external datasource is exposed as a logical MCP server so an agent's
-- MCP bindings decide which databases it can reach. The server rows are
-- managed automatically by DatasourceMcpSyncService (transport='internal');
-- they are NOT editable/deletable through the MCP admin API.
--
-- exclusive_binding=true means the server's tools are excluded from every
-- agent's global default tool set and only become callable when the agent
-- explicitly binds them. Without this, an unrestricted agent would inherit
-- every datasource MCP tool and the per-employee isolation would not hold.

ALTER TABLE aiworker_mcp_server ADD COLUMN IF NOT EXISTS server_type VARCHAR(32) NOT NULL DEFAULT 'external';
ALTER TABLE aiworker_mcp_server ADD COLUMN IF NOT EXISTS datasource_id BIGINT;
ALTER TABLE aiworker_mcp_server ADD COLUMN IF NOT EXISTS exclusive_binding BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uq_mcp_server_datasource ON aiworker_mcp_server(datasource_id);

-- Retire the "one tool reaches every database" builtins. They remain in the
-- catalog (admin can re-enable deliberately) but are off by default, so an
-- agent without explicit bindings can no longer query arbitrary datasources.
-- Runtime also excludes their function names from the global default path.
MERGE INTO aiworker_tool (
    id, name, display_name, description, tool_type, bean_name, icon,
    enabled, builtin, workspace_id, create_time, update_time, deleted
) KEY(name)
VALUES (
    2000000024,
    'DatasourceTool',
    '数据源元数据（旧版，已停用）',
    '旧版全局数据源发现工具。数据源已改为每个数据源一个 MCP Server，请在员工 MCP 标签页绑定；此工具默认停用，避免绕过员工级数据源隔离。',
    'builtin',
    'datasourceTool',
    '🗄️',
    FALSE,
    TRUE,
    1,
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP,
    0
);

MERGE INTO aiworker_tool (
    id, name, display_name, description, tool_type, bean_name, icon,
    enabled, builtin, workspace_id, create_time, update_time, deleted
) KEY(name)
VALUES (
    2000000025,
    'SqlQueryTool',
    'SQL 查询（旧版，已停用）',
    '旧版全局 SQL 查询工具。数据源已改为每个数据源一个 MCP Server，请在员工 MCP 标签页绑定；此工具默认停用，避免绕过员工级数据源隔离。',
    'builtin',
    'sqlQueryTool',
    '🧮',
    FALSE,
    TRUE,
    1,
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP,
    0
);
