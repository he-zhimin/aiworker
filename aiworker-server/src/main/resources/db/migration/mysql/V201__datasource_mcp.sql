-- V201: datasource-as-MCP (MySQL 8.0 dialect).
--
-- See the H2 V201 file for the full rationale. Each datasource is exposed as
-- an internal MCP server (transport='internal') managed by
-- DatasourceMcpSyncService; exclusive_binding=true keeps its tools out of the
-- global default tool set until an agent explicitly binds the server.
--
-- MySQL 8.0 has no ADD COLUMN IF NOT EXISTS / CREATE INDEX IF NOT EXISTS, so
-- each change is guarded through INFORMATION_SCHEMA + prepared statement to
-- stay idempotent for desktop installs that re-apply migrations.

SET @col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_mcp_server'
      AND COLUMN_NAME = 'server_type'
);
SET @stmt := IF(@col_exists = 0,
    'ALTER TABLE aiworker_mcp_server ADD COLUMN server_type VARCHAR(32) NOT NULL DEFAULT ''external''',
    'SELECT 1');
PREPARE s FROM @stmt; EXECUTE s; DEALLOCATE PREPARE s;

SET @col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_mcp_server'
      AND COLUMN_NAME = 'datasource_id'
);
SET @stmt := IF(@col_exists = 0,
    'ALTER TABLE aiworker_mcp_server ADD COLUMN datasource_id BIGINT',
    'SELECT 1');
PREPARE s FROM @stmt; EXECUTE s; DEALLOCATE PREPARE s;

SET @col_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_mcp_server'
      AND COLUMN_NAME = 'exclusive_binding'
);
SET @stmt := IF(@col_exists = 0,
    'ALTER TABLE aiworker_mcp_server ADD COLUMN exclusive_binding BOOLEAN NOT NULL DEFAULT FALSE',
    'SELECT 1');
PREPARE s FROM @stmt; EXECUTE s; DEALLOCATE PREPARE s;

SET @idx_exists := (
    SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'aiworker_mcp_server'
      AND INDEX_NAME = 'uq_mcp_server_datasource'
);
SET @stmt := IF(@idx_exists = 0,
    'CREATE UNIQUE INDEX uq_mcp_server_datasource ON aiworker_mcp_server(datasource_id)',
    'SELECT 1');
PREPARE s FROM @stmt; EXECUTE s; DEALLOCATE PREPARE s;

-- Retire the legacy global datasource builtins (see H2 file).
INSERT INTO aiworker_tool (
    id, name, display_name, description, tool_type, bean_name, icon,
    enabled, builtin, workspace_id, create_time, update_time, deleted
)
SELECT 2000000024, 'DatasourceTool', '数据源元数据（旧版，已停用）',
       '旧版全局数据源发现工具。数据源已改为每个数据源一个 MCP Server，请在员工 MCP 标签页绑定；此工具默认停用，避免绕过员工级数据源隔离。',
       'builtin', 'datasourceTool', '🗄️', FALSE, TRUE, 1, NOW(), NOW(), 0
FROM dual
WHERE NOT EXISTS (SELECT 1 FROM aiworker_tool WHERE name = 'DatasourceTool');

INSERT INTO aiworker_tool (
    id, name, display_name, description, tool_type, bean_name, icon,
    enabled, builtin, workspace_id, create_time, update_time, deleted
)
SELECT 2000000025, 'SqlQueryTool', 'SQL 查询（旧版，已停用）',
       '旧版全局 SQL 查询工具。数据源已改为每个数据源一个 MCP Server，请在员工 MCP 标签页绑定；此工具默认停用，避免绕过员工级数据源隔离。',
       'builtin', 'sqlQueryTool', '🧮', FALSE, TRUE, 1, NOW(), NOW(), 0
FROM dual
WHERE NOT EXISTS (SELECT 1 FROM aiworker_tool WHERE name = 'SqlQueryTool');

-- A pre-existing row (e.g. an admin re-enabled the legacy tool earlier) must
-- also be retired, otherwise the per-agent isolation bypass survives upgrade.
UPDATE aiworker_tool SET enabled = FALSE, update_time = NOW() WHERE name = 'DatasourceTool';
UPDATE aiworker_tool SET enabled = FALSE, update_time = NOW() WHERE name = 'SqlQueryTool';
