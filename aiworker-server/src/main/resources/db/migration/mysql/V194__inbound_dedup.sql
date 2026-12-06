-- ============================================================================
-- V194 · 入站消息去重认领表（MySQL 8.0+）
--
-- 表创建用 IF NOT EXISTS 保证幂等；索引同样用 INFORMATION_SCHEMA 守卫。
-- claimed_at 用 DATETIME，避开 TIMESTAMP 的 2038 上限。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_inbound_dedup (
    dedup_key   VARCHAR(512) NOT NULL,
    claimed_at  DATETIME     NOT NULL,
    PRIMARY KEY (dedup_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
           WHERE TABLE_SCHEMA = DATABASE()
             AND TABLE_NAME = 'aiworker_inbound_dedup'
             AND INDEX_NAME = 'idx_inbound_dedup_claimed_at');
SET @s := IF(@i = 0,
             'CREATE INDEX idx_inbound_dedup_claimed_at ON aiworker_inbound_dedup(claimed_at)',
             'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_inbound_dedup;