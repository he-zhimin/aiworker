-- ============================================================================
-- V192 · 消息游标分页索引（MySQL 8.0+）
--
-- 前端按 (conversation_id, id) 游标上拉加载更早消息；已有的
-- (conversation_id, create_time) 无法命中 id 比较条件的索引扫描。
--
-- MySQL 不支持 CREATE INDEX IF NOT EXISTS，用 INFORMATION_SCHEMA 守卫保证幂等。
-- ============================================================================

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
           WHERE TABLE_SCHEMA = DATABASE()
             AND TABLE_NAME = 'aiworker_message'
             AND INDEX_NAME = 'idx_message_conv_id');
SET @s := IF(@i = 0,
             'CREATE INDEX idx_message_conv_id ON aiworker_message(conversation_id, id)',
             'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 回滚：
-- DROP INDEX idx_message_conv_id ON aiworker_message;