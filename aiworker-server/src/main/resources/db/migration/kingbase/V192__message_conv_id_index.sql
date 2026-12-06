-- ============================================================================
-- V192 · 消息游标分页索引（Kingbase）
--
-- 前端按 (conversation_id, id) 游标上拉加载更早消息；已有的
-- (conversation_id, create_time) 无法命中 id 比较条件的索引扫描。
-- ============================================================================

CREATE INDEX IF NOT EXISTS idx_message_conv_id ON aiworker_message (conversation_id, id);

-- 回滚：
-- DROP INDEX IF EXISTS idx_message_conv_id;