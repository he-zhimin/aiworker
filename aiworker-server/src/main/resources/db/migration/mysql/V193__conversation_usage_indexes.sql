-- ============================================================================
-- V193 · 会话列表排序与 usage 统计索引（MySQL 8.0+）
--
-- MySQL 不支持 CREATE INDEX IF NOT EXISTS，用 INFORMATION_SCHEMA 守卫保证幂等。
-- ============================================================================

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
           WHERE TABLE_SCHEMA = DATABASE()
             AND TABLE_NAME = 'aiworker_conversation'
             AND INDEX_NAME = 'idx_conversation_ws_active');
SET @s := IF(@i = 0,
             'CREATE INDEX idx_conversation_ws_active ON aiworker_conversation(workspace_id, last_active_time)',
             'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @i := (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
           WHERE TABLE_SCHEMA = DATABASE()
             AND TABLE_NAME = 'aiworker_message'
             AND INDEX_NAME = 'idx_message_role_time');
SET @s := IF(@i = 0,
             'CREATE INDEX idx_message_role_time ON aiworker_message(role, create_time)',
             'SELECT 1');
PREPARE stmt FROM @s; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 回滚：
-- DROP INDEX idx_conversation_ws_active ON aiworker_conversation;
-- DROP INDEX idx_message_role_time ON aiworker_message;