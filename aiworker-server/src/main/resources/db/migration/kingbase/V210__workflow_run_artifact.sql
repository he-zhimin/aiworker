CREATE TABLE aiworker_workflow_run_artifact (
    id BIGINT NOT NULL PRIMARY KEY,
    run_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    node_name VARCHAR(128) NOT NULL,
    attempt_no INTEGER NOT NULL,
    rework_no INTEGER NOT NULL,
    relative_path VARCHAR(512) NOT NULL,
    media_type VARCHAR(128),
    byte_size BIGINT NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    required BOOLEAN NOT NULL,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uk_wf_run_artifact UNIQUE (run_id, node_name, attempt_no, rework_no, relative_path)
);
CREATE INDEX idx_wf_run_artifact_run ON aiworker_workflow_run_artifact (workspace_id, run_id);
