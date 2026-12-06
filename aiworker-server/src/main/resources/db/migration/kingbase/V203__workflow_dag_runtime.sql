ALTER TABLE aiworker_workflow_run ADD COLUMN runtime_version VARCHAR(16);
ALTER TABLE aiworker_workflow_run ADD COLUMN snapshot_ref VARCHAR(512);
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_owner VARCHAR(128);
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_expires_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE aiworker_workflow_run ADD COLUMN lease_generation BIGINT NOT NULL DEFAULT 0;
ALTER TABLE aiworker_workflow_run ADD COLUMN event_seq BIGINT NOT NULL DEFAULT 0;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN attempt_no INTEGER;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN rework_no INTEGER;
ALTER TABLE aiworker_workflow_run_step ADD COLUMN node_kind VARCHAR(32);
ALTER TABLE aiworker_workflow_run_step ADD COLUMN generation BIGINT;
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN attempt_no INTEGER;
ALTER TABLE aiworker_workflow_run_pause ADD COLUMN rework_no INTEGER;

DROP INDEX uk_workflow_pause_run_step;
CREATE UNIQUE INDEX uk_wf_pause_attempt ON aiworker_workflow_run_pause(run_id, step_id, attempt_no, rework_no);

CREATE TABLE aiworker_workflow_run_event (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    event_seq BIGINT NOT NULL,
    event_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    node_name VARCHAR(255),
    payload_json CLOB NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_wf_event_run_seq UNIQUE (run_id, event_seq),
    CONSTRAINT uk_wf_event_event_id UNIQUE (event_id),
    CONSTRAINT fk_wf_event_run FOREIGN KEY (run_id) REFERENCES aiworker_workflow_run(id)
);
CREATE INDEX idx_wf_event_workspace_run ON aiworker_workflow_run_event(workspace_id, run_id, event_seq);

CREATE TABLE aiworker_workflow_dag_attempt (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    node_name VARCHAR(255) NOT NULL,
    attempt_no INTEGER NOT NULL,
    rework_no INTEGER NOT NULL,
    dispatch_key VARCHAR(255) NOT NULL,
    state VARCHAR(32) NOT NULL,
    generation BIGINT NOT NULL,
    input_ref VARCHAR(512),
    output_ref VARCHAR(512),
    error_message VARCHAR(2000),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    completed_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_wf_attempt_dispatch UNIQUE (dispatch_key),
    CONSTRAINT uk_wf_attempt_logical UNIQUE (run_id, node_name, attempt_no, rework_no),
    CONSTRAINT fk_wf_attempt_run FOREIGN KEY (run_id) REFERENCES aiworker_workflow_run(id)
);
CREATE INDEX idx_wf_attempt_recovery ON aiworker_workflow_dag_attempt(run_id, state, generation);
