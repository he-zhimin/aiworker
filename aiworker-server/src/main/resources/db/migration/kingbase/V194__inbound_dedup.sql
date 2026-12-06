-- ============================================================================
-- V194 · 入站消息去重认领表（Kingbase）
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_inbound_dedup (
    dedup_key   VARCHAR(512) NOT NULL,
    claimed_at  TIMESTAMP    NOT NULL,
    PRIMARY KEY (dedup_key)
);

CREATE INDEX IF NOT EXISTS idx_inbound_dedup_claimed_at
    ON aiworker_inbound_dedup (claimed_at);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_inbound_dedup;