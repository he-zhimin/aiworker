-- ============================================================================
-- V187 · 文档发现建议队列（H2）
--
-- 与 MySQL / Kingbase 版本保持字段一致；JSON 以 CLOB 存储。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_wiki_discovery_suggestion (
    id                 BIGINT        NOT NULL,
    workspace_id       BIGINT        NOT NULL DEFAULT 1,
    kb_id              BIGINT        NOT NULL,
    raw_id             BIGINT,
    suggestion_type    VARCHAR(16)   NOT NULL,
    title              VARCHAR(256)  NOT NULL,
    status             VARCHAR(16)   NOT NULL DEFAULT 'pending',
    payload_json       CLOB,
    source_refs_json   CLOB,
    reason             CLOB,
    create_time        TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP     DEFAULT CURRENT_TIMESTAMP,
    deleted            INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_wiki_discovery_kb
    ON aiworker_wiki_discovery_suggestion(kb_id, status, deleted);
CREATE INDEX IF NOT EXISTS idx_wiki_discovery_ws
    ON aiworker_wiki_discovery_suggestion(workspace_id, status);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_wiki_discovery_suggestion;