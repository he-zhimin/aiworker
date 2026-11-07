-- ============================================================================
-- V182 · 统一任务看板投影表（MySQL 8.0+）
--
-- 只读派生数据：不改动四张源表，仅做写穿透投影 + 定时对账回补。
-- 与 H2/Kingbase 版本保持字段一致；索引写成表内 KEY，ENGINE=InnoDB。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_task_board_item (
    id             BIGINT        NOT NULL,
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
    started_at     TIMESTAMP     NULL,
    finished_at    TIMESTAMP     NULL,
    sort_time      TIMESTAMP     NULL,
    metadata       TEXT,
    create_time    TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time    TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted        INT           DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_board_ws_sort   (workspace_id, sort_time),
    KEY idx_board_ws_status (workspace_id, status),
    KEY idx_board_source    (source_type, source_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_task_board_item;
