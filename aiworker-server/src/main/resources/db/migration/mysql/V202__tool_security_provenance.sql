DELIMITER //
CREATE PROCEDURE add_tool_security_provenance()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND COLUMN_NAME = 'user_message_id') THEN
        ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN user_message_id BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND COLUMN_NAME = 'run_id') THEN
        ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN run_id VARCHAR(128) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND COLUMN_NAME = 'trace_id') THEN
        ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN trace_id VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND COLUMN_NAME = 'tool_call_id') THEN
        ALTER TABLE aiworker_tool_guard_audit_log ADD COLUMN tool_call_id VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND COLUMN_NAME = 'user_message_id') THEN
        ALTER TABLE aiworker_tool_approval ADD COLUMN user_message_id BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND COLUMN_NAME = 'run_id') THEN
        ALTER TABLE aiworker_tool_approval ADD COLUMN run_id VARCHAR(128) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND COLUMN_NAME = 'trace_id') THEN
        ALTER TABLE aiworker_tool_approval ADD COLUMN trace_id VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND COLUMN_NAME = 'tool_call_id') THEN
        ALTER TABLE aiworker_tool_approval ADD COLUMN tool_call_id VARCHAR(64) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND COLUMN_NAME = 'user_message_id') THEN
        ALTER TABLE aiworker_approval_resolution_log ADD COLUMN user_message_id BIGINT NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND COLUMN_NAME = 'run_id') THEN
        ALTER TABLE aiworker_approval_resolution_log ADD COLUMN run_id VARCHAR(128) NULL;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND COLUMN_NAME = 'trace_id') THEN
        ALTER TABLE aiworker_approval_resolution_log ADD COLUMN trace_id VARCHAR(64) NULL;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND INDEX_NAME = 'idx_guard_provenance_conv_time') THEN
        CREATE INDEX idx_guard_provenance_conv_time ON aiworker_tool_guard_audit_log(conversation_id, create_time);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND INDEX_NAME = 'idx_guard_provenance_message') THEN
        CREATE INDEX idx_guard_provenance_message ON aiworker_tool_guard_audit_log(user_message_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND INDEX_NAME = 'idx_guard_provenance_run') THEN
        CREATE INDEX idx_guard_provenance_run ON aiworker_tool_guard_audit_log(run_id, create_time);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_guard_audit_log' AND INDEX_NAME = 'idx_guard_provenance_call') THEN
        CREATE INDEX idx_guard_provenance_call ON aiworker_tool_guard_audit_log(tool_call_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND INDEX_NAME = 'idx_approval_provenance_conv_time') THEN
        CREATE INDEX idx_approval_provenance_conv_time ON aiworker_tool_approval(conversation_id, create_time);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND INDEX_NAME = 'idx_approval_provenance_message') THEN
        CREATE INDEX idx_approval_provenance_message ON aiworker_tool_approval(user_message_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND INDEX_NAME = 'idx_approval_provenance_run') THEN
        CREATE INDEX idx_approval_provenance_run ON aiworker_tool_approval(run_id, create_time);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_tool_approval' AND INDEX_NAME = 'idx_approval_provenance_call') THEN
        CREATE INDEX idx_approval_provenance_call ON aiworker_tool_approval(tool_call_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND INDEX_NAME = 'idx_resolution_provenance_message') THEN
        CREATE INDEX idx_resolution_provenance_message ON aiworker_approval_resolution_log(user_message_id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND INDEX_NAME = 'idx_resolution_provenance_run') THEN
        CREATE INDEX idx_resolution_provenance_run ON aiworker_approval_resolution_log(run_id, create_time);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'aiworker_approval_resolution_log' AND INDEX_NAME = 'idx_resolution_provenance_call') THEN
        CREATE INDEX idx_resolution_provenance_call ON aiworker_approval_resolution_log(tool_call_id);
    END IF;
END//
DELIMITER ;
CALL add_tool_security_provenance();
DROP PROCEDURE add_tool_security_provenance;
