-- ============================================================================
-- V194 · 入站消息去重认领表（H2）
--
-- 单实例默认仍走进程内登记表；aiworker.channel.dedup.store=db 或渠道以
-- connection_mode=webhook 接入时，认领落这张表，保证多实例只处理一次。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_inbound_dedup (
    dedup_key   VARCHAR(512) NOT NULL,
    claimed_at  TIMESTAMP    NOT NULL,
    PRIMARY KEY (dedup_key)
);

CREATE INDEX IF NOT EXISTS idx_inbound_dedup_claimed_at
    ON aiworker_inbound_dedup(claimed_at);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_inbound_dedup;