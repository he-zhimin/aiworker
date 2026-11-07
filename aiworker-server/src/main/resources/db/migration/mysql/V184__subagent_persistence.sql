-- ============================================================================
-- V184 · 子代理委派持久化表（MySQL 8.0+）
--
-- P0-1：把 SubagentRegistry 的内存委派树改成"内存缓存 + DB 落地"，使委派树
-- 跨重启/跨实例可见，并为后续 --resume 断点续跑提供依据。
--
-- 与 H2/Kingbase 版本保持字段一致；索引写成表内 KEY，ENGINE=InnoDB。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_subagent (
    id                     BIGINT        NOT NULL,
    subagent_id            VARCHAR(64)   NOT NULL,
    parent_conversation_id VARCHAR(64)   NOT NULL,
    child_conversation_id  VARCHAR(64)   NOT NULL,
    parent_subagent_id     VARCHAR(64),
    agent_id               BIGINT,
    goal                   VARCHAR(1024),
    status                 VARCHAR(32)   NOT NULL,
    depth                  INT           NOT NULL DEFAULT 1,
    root_conversation_id   VARCHAR(64)   NOT NULL,
    tool_count             INT           NOT NULL DEFAULT 0,
    last_tool              VARCHAR(255),
    current_phase          VARCHAR(64),
    started_at             TIMESTAMP     NULL,
    ended_at               TIMESTAMP     NULL,
    result                 TEXT,
    create_time            TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time            TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted                INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_subagent_sid (subagent_id),
    KEY idx_subagent_root   (root_conversation_id, status),
    KEY idx_subagent_parent (parent_conversation_id),
    KEY idx_subagent_agent  (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_subagent;