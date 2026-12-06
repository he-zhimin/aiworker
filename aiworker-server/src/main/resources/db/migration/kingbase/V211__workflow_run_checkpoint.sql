CREATE TABLE aiworker_workflow_run_checkpoint (
    id BIGINT NOT NULL PRIMARY KEY,
    run_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    label VARCHAR(128),
    state VARCHAR(32) NOT NULL,
    relative_dir VARCHAR(512) NOT NULL,
    file_count INTEGER NOT NULL,
    byte_size BIGINT NOT NULL,
    manifest_sha256 VARCHAR(64) NOT NULL,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE
);
CREATE INDEX idx_wf_run_checkpoint_run ON aiworker_workflow_run_checkpoint (workspace_id, run_id, create_time);
