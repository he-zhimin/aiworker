-- ============================================================================
-- V188 · SOP（会话内流程状态机）（Kingbase / PostgreSQL）
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_sop (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    version               VARCHAR(32)   NOT NULL DEFAULT '1.0.0',
    status                VARCHAR(16)   NOT NULL DEFAULT 'draft',
    graph_json            TEXT          NOT NULL,
    trigger_intents_json  TEXT,
    created_by            BIGINT,
    create_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_sop_ws_name
    ON aiworker_sop(workspace_id, name, deleted);
CREATE INDEX IF NOT EXISTS idx_sop_ws_status
    ON aiworker_sop(workspace_id, status, deleted);
CREATE INDEX IF NOT EXISTS idx_sop_agent
    ON aiworker_sop(agent_id, status);

CREATE TABLE IF NOT EXISTS aiworker_conversation_sop_state (
    id               BIGINT        NOT NULL,
    conversation_id  VARCHAR(128)  NOT NULL,
    workspace_id     BIGINT        NOT NULL DEFAULT 1,
    sop_id           BIGINT        NOT NULL,
    node_id          VARCHAR(128)  NOT NULL,
    slots_json       TEXT,
    status           VARCHAR(16)   NOT NULL DEFAULT 'active',
    started_at       TIMESTAMP,
    create_time      TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted          INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_css_conversation
    ON aiworker_conversation_sop_state(conversation_id, deleted);
CREATE INDEX IF NOT EXISTS idx_css_sop
    ON aiworker_conversation_sop_state(sop_id, status);
CREATE INDEX IF NOT EXISTS idx_css_ws
    ON aiworker_conversation_sop_state(workspace_id, status);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_conversation_sop_state;
-- DROP TABLE IF EXISTS aiworker_sop;