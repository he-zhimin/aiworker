-- Phase 8.2: unified per-run telemetry (run/llm/tool/gate rows).
CREATE TABLE aiworker_workflow_run_telemetry (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    category VARCHAR(16) NOT NULL,
    node_name VARCHAR(128),
    attempt_no INTEGER,
    rework_no INTEGER,
    tool_name VARCHAR(200),
    args_hash VARCHAR(64),
    gate_id BIGINT,
    gate_name VARCHAR(128),
    phase VARCHAR(32),
    provider VARCHAR(100),
    model VARCHAR(200),
    prompt_tokens BIGINT NOT NULL,
    completion_tokens BIGINT NOT NULL,
    cache_read_tokens BIGINT NOT NULL,
    cache_write_tokens BIGINT NOT NULL,
    reasoning_tokens BIGINT NOT NULL,
    duration_ms BIGINT NOT NULL,
    queue_wait_ms BIGINT NOT NULL,
    state VARCHAR(24),
    error_type VARCHAR(64),
    error_message VARCHAR(500),
    cost_amount DECIMAL(18,6),
    cost_status VARCHAR(16),
    currency VARCHAR(16),
    price_version_id BIGINT,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_telemetry_run ON aiworker_workflow_run_telemetry (run_id, category);
CREATE INDEX idx_telemetry_ws_time ON aiworker_workflow_run_telemetry (workspace_id, create_time);
