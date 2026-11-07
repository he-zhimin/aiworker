-- Per-account employee visibility.
ALTER TABLE aiworker_user ADD COLUMN agent_scope VARCHAR(16) NOT NULL DEFAULT 'all';

CREATE TABLE IF NOT EXISTS aiworker_user_agent_access (
    id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_agent_access (user_id, agent_id),
    KEY idx_user_agent_access_agent (agent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
