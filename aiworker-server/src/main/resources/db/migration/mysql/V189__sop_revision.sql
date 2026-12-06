-- ============================================================================
-- V189 · SOP 版本快照（MySQL 8.0+）
--
-- 每次创建/更新/发布写入一条不可变快照；回滚把快照内容恢复到主表并转为 draft。
-- 与 H2 / Kingbase 版本保持字段一致。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_sop_revision (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    sop_id                BIGINT        NOT NULL,
    version               VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    status                VARCHAR(16)   NOT NULL,
    graph_json            LONGTEXT      NOT NULL,
    trigger_intents_json  LONGTEXT,
    note                  VARCHAR(255),
    created_by            BIGINT,
    create_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sop_revision (sop_id, version, deleted),
    KEY idx_sop_revision_sop (sop_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_sop_revision;