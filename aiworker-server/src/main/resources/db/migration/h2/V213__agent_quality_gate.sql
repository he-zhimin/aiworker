CREATE TABLE aiworker_agent_quality_gate (
    id BIGINT NOT NULL PRIMARY KEY,
    agent_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    mode VARCHAR(16) NOT NULL,
    stage VARCHAR(24) NOT NULL,
    on_failure VARCHAR(16) NOT NULL,
    execution_scope VARCHAR(16) NOT NULL,
    command_text VARCHAR(2048),
    timeout_secs INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    sort_order INTEGER NOT NULL,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    update_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE UNIQUE INDEX uk_agent_gate_name ON aiworker_agent_quality_gate (agent_id, name);
CREATE INDEX idx_agent_gate_stage ON aiworker_agent_quality_gate (workspace_id, agent_id, stage, enabled, sort_order);
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN gate_id BIGINT;
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN gate_name VARCHAR(128);
