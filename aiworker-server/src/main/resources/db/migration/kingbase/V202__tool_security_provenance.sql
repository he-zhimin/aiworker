ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN IF NOT EXISTS user_message_id BIGINT NULL;
ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN IF NOT EXISTS run_id VARCHAR(128) NULL;
ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64) NULL;
ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN IF NOT EXISTS tool_call_id VARCHAR(64) NULL;

ALTER TABLE aiworker_tool_approval ADD COLUMN IF NOT EXISTS user_message_id BIGINT NULL;
ALTER TABLE aiworker_tool_approval ADD COLUMN IF NOT EXISTS run_id VARCHAR(128) NULL;
ALTER TABLE aiworker_tool_approval ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64) NULL;
ALTER TABLE aiworker_tool_approval ADD COLUMN IF NOT EXISTS tool_call_id VARCHAR(64) NULL;

ALTER TABLE aiworker_approval_resolution_log ADD COLUMN IF NOT EXISTS user_message_id BIGINT NULL;
ALTER TABLE aiworker_approval_resolution_log ADD COLUMN IF NOT EXISTS run_id VARCHAR(128) NULL;
ALTER TABLE aiworker_approval_resolution_log ADD COLUMN IF NOT EXISTS trace_id VARCHAR(64) NULL;

CREATE INDEX IF NOT EXISTS idx_guard_provenance_conv_time ON aiworker_tool_guard_audit_log(conversation_id, create_time);
CREATE INDEX IF NOT EXISTS idx_guard_provenance_message ON aiworker_tool_guard_audit_log(user_message_id);
CREATE INDEX IF NOT EXISTS idx_guard_provenance_run ON aiworker_tool_guard_audit_log(run_id, create_time);
CREATE INDEX IF NOT EXISTS idx_guard_provenance_call ON aiworker_tool_guard_audit_log(tool_call_id);
CREATE INDEX IF NOT EXISTS idx_approval_provenance_conv_time ON aiworker_tool_approval(conversation_id, create_time);
CREATE INDEX IF NOT EXISTS idx_approval_provenance_message ON aiworker_tool_approval(user_message_id);
CREATE INDEX IF NOT EXISTS idx_approval_provenance_run ON aiworker_tool_approval(run_id, create_time);
CREATE INDEX IF NOT EXISTS idx_approval_provenance_call ON aiworker_tool_approval(tool_call_id);
CREATE INDEX IF NOT EXISTS idx_resolution_provenance_message ON aiworker_approval_resolution_log(user_message_id);
CREATE INDEX IF NOT EXISTS idx_resolution_provenance_run ON aiworker_approval_resolution_log(run_id, create_time);
CREATE INDEX IF NOT EXISTS idx_resolution_provenance_call ON aiworker_approval_resolution_log(tool_call_id);
