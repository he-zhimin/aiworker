CREATE TABLE aiworker_workflow_trigger_dispatch (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    workspace_id BIGINT NOT NULL,
    trigger_id BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    completed_at DATETIME(6),
    CONSTRAINT uk_wf_trigger_dispatch_event UNIQUE (event_id)
) ENGINE=InnoDB;
CREATE INDEX idx_wf_trigger_dispatch_scope ON aiworker_workflow_trigger_dispatch(workspace_id, trigger_id, state);
