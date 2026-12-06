CREATE TABLE aiworker_requirement_delivery (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    requirement_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    repo_url VARCHAR(1024),
    provider VARCHAR(32) NOT NULL,
    provider_project_ref VARCHAR(512),
    source_branch VARCHAR(256) NOT NULL,
    target_branch VARCHAR(256) NOT NULL,
    pr_number INT,
    pr_url VARCHAR(1024),
    state VARCHAR(24) NOT NULL,
    merged_at DATETIME(6),
    workflow_run_id BIGINT,
    last_synced_at DATETIME(6),
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_requirement_delivery_repo
    ON aiworker_requirement_delivery (requirement_id, project_id);
CREATE INDEX idx_requirement_delivery_run
    ON aiworker_requirement_delivery (workspace_id, workflow_run_id);
