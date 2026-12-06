-- Phase 8.4: run evaluation snapshots and suggested changes.
CREATE TABLE aiworker_workflow_run_evaluation (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    revision_id BIGINT,
    metrics_json TEXT NOT NULL,
    findings_json TEXT NOT NULL,
    overall_score DECIMAL(6,2) NOT NULL,
    created_by BIGINT,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_eval_run ON aiworker_workflow_run_evaluation (run_id, create_time);
CREATE TABLE aiworker_workflow_run_suggestion (
    id BIGINT NOT NULL PRIMARY KEY,
    evaluation_id BIGINT NOT NULL,
    workspace_id BIGINT NOT NULL,
    workflow_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    type VARCHAR(32) NOT NULL,
    target_json TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    rationale VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL,
    applied_revision_id BIGINT,
    applied_by BIGINT,
    applied_at TIMESTAMP WITH TIME ZONE,
    create_time TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_suggestion_eval ON aiworker_workflow_run_suggestion (evaluation_id);
CREATE INDEX idx_suggestion_ws_status ON aiworker_workflow_run_suggestion (workspace_id, status);
