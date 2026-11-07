-- ============================================================================
-- V182 · 统一任务看板投影表（H2）
--
-- 只读派生数据：不改动 team_task / workflow_execution / trigger_execution /
-- conversation 四张源表，仅做写穿透投影 + 定时对账回补。
-- 回滚安全：DROP TABLE aiworker_task_board_item 不影响任何源数据。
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
