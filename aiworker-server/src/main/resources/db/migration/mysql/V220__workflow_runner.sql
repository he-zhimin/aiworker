-- Phase 9: remote runner registry and task leases.
CREATE TABLE aiworker_runner (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    version VARCHAR(64),
    protocol_version INT NOT NULL,
    capabilities_json TEXT,
    status VARCHAR(16) NOT NULL,
    last_heartbeat_at DATETIME(6),
    created_by BIGINT,
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_runner_token ON aiworker_runner (token_hash);
CREATE INDEX idx_runner_ws_status ON aiworker_runner (workspace_id, status);

CREATE TABLE aiworker_runner_task (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    node_name VARCHAR(128) NOT NULL,
    attempt_no INT NOT NULL,
    rework_no INT NOT NULL,
    generation BIGINT NOT NULL,
    dispatch_key VARCHAR(191) NOT NULL,
    command_text TEXT NOT NULL,
    timeout_seconds INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    runner_id BIGINT,
    lease_id VARCHAR(64),
    lease_expires_at DATETIME(6),
    attempts INT NOT NULL,
    max_attempts INT NOT NULL,
    exit_code INT,
    output_ref VARCHAR(255),
    error_message VARCHAR(1000),
    cancel_requested INT NOT NULL,
    create_time DATETIME(6) NOT NULL,
    claimed_at DATETIME(6),
    started_at DATETIME(6),
    finished_at DATETIME(6),
    update_time DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_runner_task_dispatch ON aiworker_runner_task (dispatch_key);
CREATE INDEX idx_runner_task_queue ON aiworker_runner_task (workspace_id, status, create_time);
CREATE INDEX idx_runner_task_lease ON aiworker_runner_task (status, lease_expires_at);
CREATE INDEX idx_runner_task_run ON aiworker_runner_task (run_id, status);

ALTER TABLE aiworker_workflow_run ADD COLUMN cancel_requested_at DATETIME(6) NULL;
