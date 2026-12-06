-- ============================================================================
-- V187 · 文档发现建议队列（MySQL 8.0+）
--
-- 从原始材料中由 LLM 发现的 SOP / 工具 / warning 草稿进入人工审核队列。
-- 确认后才创建 aiworker_sop 或 aiworker_tool 草稿，避免模型幻觉直接落库。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_wiki_discovery_suggestion (
    id                 BIGINT        NOT NULL,
    workspace_id       BIGINT        NOT NULL DEFAULT 1,
    kb_id              BIGINT        NOT NULL,
    raw_id             BIGINT,
    suggestion_type    VARCHAR(16)   NOT NULL,
    title              VARCHAR(256)  NOT NULL,
    status             VARCHAR(16)   NOT NULL DEFAULT 'pending',
    payload_json       LONGTEXT,
    source_refs_json   LONGTEXT,
    reason             TEXT,
    create_time        TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_wiki_discovery_kb (kb_id, status, deleted),
    KEY idx_wiki_discovery_ws (workspace_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_wiki_discovery_suggestion;