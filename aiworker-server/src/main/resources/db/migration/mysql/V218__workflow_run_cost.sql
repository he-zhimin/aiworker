-- Phase 8.3: per-run cost roll-up computed from LLM telemetry.
CREATE TABLE aiworker_workflow_run_cost (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    currency VARCHAR(16),
    cost_status VARCHAR(16) NOT NULL,
    prompt_tokens BIGINT NOT NULL,
    completion_tokens BIGINT NOT NULL,
    cache_read_tokens BIGINT NOT NULL,
    cache_write_tokens BIGINT NOT NULL,
    reasoning_tokens BIGINT NOT NULL,
    input_amount DECIMAL(18,6),
    output_amount DECIMAL(18,6),
    cache_read_amount DECIMAL(18,6),
    cache_write_amount DECIMAL(18,6),
    reasoning_amount DECIMAL(18,6),
    total_amount DECIMAL(18,6),
    unpriced_tokens BIGINT NOT NULL,
    computed_at DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_run_cost ON aiworker_workflow_run_cost (run_id);
CREATE INDEX idx_run_cost_ws ON aiworker_workflow_run_cost (workspace_id, computed_at);
CREATE INDEX idx_run_cost_wf ON aiworker_workflow_run_cost (workflow_id);
