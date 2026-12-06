-- ============================================================================
-- V190 · SOP 员工级分支（Kingbase / PostgreSQL）
-- ============================================================================

ALTER TABLE aiworker_conversation_sop_state ADD COLUMN IF NOT EXISTS branch_id BIGINT;

CREATE TABLE IF NOT EXISTS aiworker_agent_sop_branch (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT        NOT NULL,
    sop_id                BIGINT        NOT NULL,
    base_version          VARCHAR(32)   NOT NULL,
    head_version          VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    graph_json            TEXT          NOT NULL,
    trigger_intents_json  TEXT,
    sync_state            VARCHAR(16)   NOT NULL DEFAULT 'synced',
    status                VARCHAR(16)   NOT NULL DEFAULT 'active',
    created_by            BIGINT,
    create_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_sop_branch
    ON aiworker_agent_sop_branch(agent_id, sop_id, deleted);
CREATE INDEX IF NOT EXISTS idx_agent_sop_branch_sop
    ON aiworker_agent_sop_branch(sop_id, status);

CREATE TABLE IF NOT EXISTS aiworker_agent_sop_branch_version (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT        NOT NULL,
    sop_id                BIGINT        NOT NULL,
    branch_id             BIGINT        NOT NULL,
    version               VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    graph_json            TEXT          NOT NULL,
    trigger_intents_json  TEXT,
    note                  VARCHAR(255),
    created_by            BIGINT,
    create_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_sop_branch_version
    ON aiworker_agent_sop_branch_version(branch_id, version, deleted);
CREATE INDEX IF NOT EXISTS idx_agent_sop_branch_version_branch
    ON aiworker_agent_sop_branch_version(branch_id, create_time);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_agent_sop_branch_version;
-- DROP TABLE IF EXISTS aiworker_agent_sop_branch;
-- ALTER TABLE aiworker_conversation_sop_state DROP COLUMN branch_id;