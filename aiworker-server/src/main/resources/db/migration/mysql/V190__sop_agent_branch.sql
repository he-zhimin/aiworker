-- ============================================================================
-- V190 · SOP 员工级分支（MySQL 8.0+）
--
-- 共享主版本（aiworker_sop）+ 每个员工一条私有分支，支持 sync / promote / rollback。
-- 对话状态记录 branch_id，运行时优先使用分支内容。
-- ============================================================================

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE()
               AND TABLE_NAME = 'aiworker_conversation_sop_state'
               AND COLUMN_NAME = 'branch_id');
SET @ddl := IF(@col = 0,
    'ALTER TABLE aiworker_conversation_sop_state ADD COLUMN branch_id BIGINT NULL',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS aiworker_agent_sop_branch (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT        NOT NULL,
    sop_id                BIGINT        NOT NULL,
    base_version          VARCHAR(32)   NOT NULL,
    head_version          VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    graph_json            LONGTEXT      NOT NULL,
    trigger_intents_json  LONGTEXT,
    sync_state            VARCHAR(16)   NOT NULL DEFAULT 'synced',
    status                VARCHAR(16)   NOT NULL DEFAULT 'active',
    created_by            BIGINT,
    create_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_sop_branch (agent_id, sop_id, deleted),
    KEY idx_agent_sop_branch_sop (sop_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS aiworker_agent_sop_branch_version (
    id                    BIGINT        NOT NULL,
    workspace_id          BIGINT        NOT NULL DEFAULT 1,
    agent_id              BIGINT        NOT NULL,
    sop_id                BIGINT        NOT NULL,
    branch_id             BIGINT        NOT NULL,
    version               VARCHAR(32)   NOT NULL,
    name                  VARCHAR(128)  NOT NULL,
    description           TEXT,
    graph_json            LONGTEXT      NOT NULL,
    trigger_intents_json  LONGTEXT,
    note                  VARCHAR(255),
    created_by            BIGINT,
    create_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP,
    update_time           TIMESTAMP     NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted               INT           NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_sop_branch_version (branch_id, version, deleted),
    KEY idx_agent_sop_branch_version_branch (branch_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 回滚：
-- DROP TABLE IF EXISTS aiworker_agent_sop_branch_version;
-- DROP TABLE IF EXISTS aiworker_agent_sop_branch;
-- ALTER TABLE aiworker_conversation_sop_state DROP COLUMN branch_id;