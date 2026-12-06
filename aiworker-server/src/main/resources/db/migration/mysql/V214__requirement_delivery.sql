CREATE TABLE aiworker_requirement (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    project_id BIGINT,
    title VARCHAR(256) NOT NULL,
    description TEXT,
    source VARCHAR(32) NOT NULL,
    status VARCHAR(24) NOT NULL,
    owner_id BIGINT,
    conversation_id BIGINT,
    workflow_id BIGINT,
    completed_at DATETIME(6),
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0
) ENGINE=InnoDB;
CREATE INDEX idx_requirement_ws_status ON aiworker_requirement (workspace_id, status, deleted);
CREATE INDEX idx_requirement_ws_updated ON aiworker_requirement (workspace_id, update_time);

CREATE TABLE aiworker_requirement_issue_link (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    requirement_id BIGINT NOT NULL,
    source VARCHAR(32) NOT NULL,
    external_id VARCHAR(128) NOT NULL,
    external_url VARCHAR(1024),
    sync_status VARCHAR(24) NOT NULL,
    last_synced_at DATETIME(6),
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_requirement_issue_external
    ON aiworker_requirement_issue_link (workspace_id, source, external_id);
CREATE INDEX idx_requirement_issue_req ON aiworker_requirement_issue_link (requirement_id);
