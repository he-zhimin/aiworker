-- Per-account employee visibility.
-- all      = every employee in the company
-- assigned = only employees listed in aiworker_user_agent_access
ALTER TABLE aiworker_user ADD COLUMN IF NOT EXISTS agent_scope VARCHAR(16) NOT NULL DEFAULT 'all';

CREATE TABLE IF NOT EXISTS aiworker_user_agent_access (
    id BIGINT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_agent_access UNIQUE (user_id, agent_id)
);

CREATE INDEX IF NOT EXISTS idx_user_agent_access_agent ON aiworker_user_agent_access(agent_id);
