-- ============================================================================
-- V182 · 统一任务看板投影表（KingbaseES）
--
-- 只读派生数据：不改动四张源表，仅做写穿透投影 + 定时对账回补。
-- 与 H2 版本同构：索引写在表外 CREATE INDEX IF NOT EXISTS。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_task_board_item (
    id             BIGINT PRIMARY KEY,
    workspace_id   BIGINT        NOT NULL,
    source_type    VARCHAR(32)   NOT NULL,
    source_id      VARCHAR(64)   NOT NULL,
    title          VARCHAR(512),
    status         VARCHAR(32)   NOT NULL,
    agent_id       BIGINT,
    team_id        BIGINT,
    requester      VARCHAR(128),
    channel        VARCHAR(32),
    failure_count  INT           DEFAULT 0,
    waiting_reason VARCHAR(64),
    started_at     TIMESTAMP,
    finished_at    TIMESTAMP,
    sort_time      TIMESTAMP,
    metadata       TEXT,
    create_time    TIMESTAMP,
    update_time    TIMESTAMP,
    deleted        INT           DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_board_ws_sort   ON aiworker_task_board_item (workspace_id, sort_time);
CREATE INDEX IF NOT EXISTS idx_board_ws_status ON aiworker_task_board_item (workspace_id, status);
CREATE INDEX IF NOT EXISTS idx_board_source    ON aiworker_task_board_item (source_type, source_id);

-- 回滚：
-- DROP INDEX IF EXISTS idx_board_ws_sort;
-- DROP INDEX IF EXISTS idx_board_ws_status;
-- DROP INDEX IF EXISTS idx_board_source;
-- DROP TABLE IF EXISTS aiworker_task_board_item;
