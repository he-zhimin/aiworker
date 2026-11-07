-- ============================================================================
-- V184 · 子代理委派持久化表（KingbaseES）
--
-- P0-1：把 SubagentRegistry 的内存委派树改成"内存缓存 + DB 落地"，使委派树
-- 跨重启/跨实例可见，并为后续 --resume 断点续跑提供依据。
--
-- 与 H2 版本同构：索引写在表外 CREATE INDEX IF NOT EXISTS。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_subagent (
    id                    BIGINT        NOT NULL PRIMARY KEY,
    subagent_id           VARCHAR(64)   NOT NULL,
    parent_conversation_id VARCHAR(64)  NOT NULL,
    child_conversation_id VARCHAR(64)   NOT NULL,
    parent_subagent_id    VARCHAR(64),
    agent_id              BIGINT,
    goal                  VARCHAR(1024),
    status                VARCHAR(32)   NOT NULL,
    depth                 INT           NOT NULL DEFAULT 1,
    root_conversation_id  VARCHAR(64)   NOT NULL,
    tool_count            INT           NOT NULL DEFAULT 0,
    last_tool             VARCHAR(255),
    current_phase         VARCHAR(64),
    started_at            TIMESTAMP     NOT NULL,
    ended_at              TIMESTAMP,
    result                TEXT,
    create_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_subagent_sid ON aiworker_subagent (subagent_id);
CREATE INDEX IF NOT EXISTS idx_subagent_root      ON aiworker_subagent (root_conversation_id, status);
CREATE INDEX IF NOT EXISTS idx_subagent_parent    ON aiworker_subagent (parent_conversation_id);
CREATE INDEX IF NOT EXISTS idx_subagent_agent     ON aiworker_subagent (agent_id);

-- 回滚：
-- DROP INDEX IF EXISTS uk_subagent_sid;
-- DROP INDEX IF EXISTS idx_subagent_root;
-- DROP INDEX IF EXISTS idx_subagent_parent;
-- DROP INDEX IF EXISTS idx_subagent_agent;
-- DROP TABLE IF EXISTS aiworker_subagent;