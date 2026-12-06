CREATE TABLE aiworker_workflow_run_preview (
    id BIGINT NOT NULL PRIMARY KEY,
    run_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    state VARCHAR(32) NOT NULL,
    source_relative_dir VARCHAR(512),
    relative_dir VARCHAR(512) NOT NULL,
    file_count INT NOT NULL,
    byte_size BIGINT NOT NULL,
    create_time DATETIME(6) NOT NULL,
    expires_at DATETIME(6)
) ENGINE=InnoDB;
CREATE INDEX idx_wf_run_preview_run ON aiworker_workflow_run_preview (workspace_id, run_id, create_time);
