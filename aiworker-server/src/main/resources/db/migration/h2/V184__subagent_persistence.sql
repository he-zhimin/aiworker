-- ============================================================================
-- V184 · 子代理委派持久化表（H2）
--
-- P0-1：把 SubagentRegistry 的内存委派树改成"内存缓存 + DB 落地"，使委派树
-- 跨重启/跨实例可见，并为后续 --resume 断点续跑提供依据。
--
-- 设计要点：
--   1. 每行 = 一个子代理实例的完整生命周期（register → 终态）。不删除行，
--      用 status + ended_at 表达结束，保留审计/对账痕迹。
--   2. 热路径不落库：register/unregister 只改内存表，由旁路 @Async 监听器
--      异步写库（对齐 audit 的 insertAsync 模式），不阻塞 agent 循环。
--   3. subagent_id 唯一；root_conversation_id 索引支撑"按会话查整棵委派树"。
--   4. 回滚安全：DROP TABLE aiworker_subagent 不影响任何源数据。
-- ============================================================================

CREATE TABLE IF NOT EXISTS aiworker_subagent (
    id                    BIGINT        NOT NULL PRIMARY KEY,
    subagent_id           VARCHAR(64)   NOT NULL,
    parent_conversation_id VARCHAR(64)  NOT NULL,
    child_conversation_id VARCHAR(64)   NOT NULL,
    parent_subagent_id    VARCHAR(64),
    agent_id              BIGINT,
    goal                  VARCHAR(1024),
    status                VARCHAR(32)   NOT NULL,
    depth                 INT           NOT NULL DEFAULT 1,
    root_conversation_id  VARCHAR(64)   NOT NULL,
    tool_count            INT           NOT NULL DEFAULT 0,
    last_tool             VARCHAR(255),
    current_phase         VARCHAR(64),
    started_at            TIMESTAMP     NOT NULL,
    ended_at              TIMESTAMP,
    result                TEXT,
    create_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_subagent_sid ON aiworker_subagent (subagent_id);
CREATE INDEX IF NOT EXISTS idx_subagent_root      ON aiworker_subagent (root_conversation_id, status);
CREATE INDEX IF NOT EXISTS idx_subagent_parent    ON aiworker_subagent (parent_conversation_id);
CREATE INDEX IF NOT EXISTS idx_subagent_agent     ON aiworker_subagent (agent_id);

-- 回滚：
-- DROP INDEX IF EXISTS uk_subagent_sid;
-- DROP INDEX IF EXISTS idx_subagent_root;
-- DROP INDEX IF EXISTS idx_subagent_parent;
-- DROP INDEX IF EXISTS idx_subagent_agent;
-- DROP TABLE IF EXISTS aiworker_subagent;