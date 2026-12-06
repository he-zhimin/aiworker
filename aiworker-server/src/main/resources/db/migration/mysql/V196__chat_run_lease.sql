-- ============================================================================
-- V196 · 会话运行租约（MySQL）
--
-- 多实例下同一个 conversationId 只允许一个节点跑 Agent 回合；节点崩溃后
-- 租约过期可被其他节点接管。单实例默认关闭（aiworker.stream.run-lease.enabled）。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_chat_run (
    conversation_id VARCHAR(255) NOT NULL,
    owner           VARCHAR(128) NOT NULL,
    lease_until     DATETIME(3)  NOT NULL,
    status          VARCHAR(32)  NOT NULL,
    updated_at      DATETIME(3)  NOT NULL,
    PRIMARY KEY (conversation_id),
    KEY idx_chat_run_lease_until (lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_chat_run;