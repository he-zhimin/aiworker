-- ============================================================================
-- V189 · SOP 版本快照（Kingbase / PostgreSQL）
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_sop_revision (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    sop_id                BIGINT        NOT NULL,
    version               VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    status                VARCHAR(16)   NOT NULL,
    graph_json            TEXT          NOT NULL,
    trigger_intents_json  TEXT,
    note                  VARCHAR(255),
    created_by            BIGINT,
    create_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sop_revision
    ON aiworker_sop_revision(sop_id, version, deleted);
CREATE INDEX IF NOT EXISTS idx_sop_revision_sop
    ON aiworker_sop_revision(sop_id, create_time);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_sop_revision;