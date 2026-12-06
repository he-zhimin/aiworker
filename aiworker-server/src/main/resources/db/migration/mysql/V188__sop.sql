-- ============================================================================
-- V188 · SOP（会话内流程状态机）（MySQL 8.0+）
--
-- aiworker_sop              — 可发布的 SOP 定义（图 JSON + 触发意图）
-- aiworker_conversation_sop_state — 每个会话的活动 SOP / 当前节点 / 槽位
--
-- 与 H2 / Kingbase 版本保持字段一致；JSON 以 LONGTEXT 存储。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_sop (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    version               VARCHAR(32)   NOT NULL DEFAULT '1.0.0',
    status                VARCHAR(16)   NOT NULL DEFAULT 'draft',
    graph_json            LONGTEXT      NOT NULL,
    trigger_intents_json  LONGTEXT,
    created_by            BIGINT,
    create_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sop_ws_name (workspace_id, name, deleted),
    KEY idx_sop_ws_status (workspace_id, status, deleted),
    KEY idx_sop_agent (agent_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS aiworker_conversation_sop_state (
    id               BIGINT        NOT NULL,
    conversation_id  VARCHAR(128)  NOT NULL,
    workspace_id     BIGINT        NOT NULL DEFAULT 1,
    sop_id           BIGINT        NOT NULL,
    node_id          VARCHAR(128)  NOT NULL,
    slots_json       LONGTEXT,
    status           VARCHAR(16)   NOT NULL DEFAULT 'active',
    started_at       TIMESTAMP     NULL,
    create_time      TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted          INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_css_conversation (conversation_id, deleted),
    KEY idx_css_sop (sop_id, status),
    KEY idx_css_ws (workspace_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_conversation_sop_state;
-- DROP TABLE IF EXISTS aiworker_sop;