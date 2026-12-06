-- ============================================================================
-- V193 · 会话列表排序与 usage 统计索引（H2）
--
-- 1) 会话列表按 workspace + 最近活跃倒序分页；
-- 2) Token usage 统计按 role + 时间窗聚合。
-- ============================================================================

CREATE INDEX IF NOT EXISTS idx_conversation_ws_active
    ON aiworker_conversation(workspace_id, last_active_time);

CREATE INDEX IF NOT EXISTS idx_message_role_time
    ON aiworker_message(role, create_time);

-- 回滚：
-- DROP INDEX IF EXISTS idx_conversation_ws_active;
-- DROP INDEX IF EXISTS idx_message_role_time;