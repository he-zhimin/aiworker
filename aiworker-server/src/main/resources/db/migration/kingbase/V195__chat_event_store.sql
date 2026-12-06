-- ============================================================================
-- V195 · SSE 事件持久化（KingbaseES）
--
-- 单实例默认不落库（aiworker.stream.event-store.enabled=false）；多实例或
-- 需要跨节点重放时打开。seq 与 SSE 协议的 id 一致，重连按 seq 续传。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_chat_event (
    conversation_id VARCHAR(255) NOT NULL,
    seq             BIGINT       NOT NULL,
    event_name      VARCHAR(64)  NOT NULL,
    payload         TEXT         NOT NULL,
    created_at      TIMESTAMP    NOT NULL,
    PRIMARY KEY (conversation_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_chat_event_created_at
    ON aiworker_chat_event(created_at);

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_chat_event;