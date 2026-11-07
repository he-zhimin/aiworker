-- V10: 声明式 Hook 系统
-- aiworker_hook       hook 定义（YAML 文件或 UI 写入）
-- aiworker_hook_run   hook 触发审计（可选，按 aiworker.hooks.audit.enabled 开关）
-- (原本命名为 V9 但与 V9__usage_cache_tokens.sql 撞号；重命名为 V10 以共存)

CREATE TABLE IF NOT EXISTS aiworker_hook (
    id                  BIGINT       NOT NULL PRIMARY KEY,
    name                VARCHAR(128) NOT NULL,
    description         VARCHAR(512),
    enabled             TINYINT(1)   NOT NULL DEFAULT 1,
    event_type          VARCHAR(64)  NOT NULL,         -- e.g. 'agent:end' / 'tool:error'
    match_expression    TEXT,                          -- JSON: {toolName:'shell.*', 'payload.exitCode.gt':0}
    action_kind         VARCHAR(32)  NOT NULL,         -- BUILTIN | HTTP | SHELL | CHANNEL_MESSAGE
    action_config       TEXT         NOT NULL,         -- JSON: {op:'log.info', arg:'...'} or {method,url,body}
    rate_limit_per_min  INT          DEFAULT 60,
    timeout_ms          INT          DEFAULT 3000,
    source              VARCHAR(16)  DEFAULT 'db',     -- db | file
    created_at          DATETIME     NOT NULL,
    updated_at          DATETIME     NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_hook_event_type ON aiworker_hook(event_type);
CREATE INDEX IF NOT EXISTS idx_hook_enabled    ON aiworker_hook(enabled);

CREATE TABLE IF NOT EXISTS aiworker_hook_run (
    id           BIGINT       NOT NULL PRIMARY KEY,
    hook_id      BIGINT       NOT NULL,
    event_type   VARCHAR(64)  NOT NULL,
    status       VARCHAR(16)  NOT NULL,  -- SUCCESS | FAILED | TIMEOUT | RATE_LIMITED | BLOCKED
    duration_ms  INT          DEFAULT 0,
    message      VARCHAR(512),
    created_at   DATETIME     NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_hook_run_hook_id  ON aiworker_hook_run(hook_id);
CREATE INDEX IF NOT EXISTS idx_hook_run_created  ON aiworker_hook_run(created_at);
