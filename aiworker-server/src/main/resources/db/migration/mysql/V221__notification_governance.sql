-- Phase 10.1: persisted notifications plus per-user delivery preferences.
CREATE TABLE aiworker_notification (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    category VARCHAR(64) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    title VARCHAR(255) NOT NULL,
    body VARCHAR(4000),
    resource_type VARCHAR(64),
    resource_id VARCHAR(128),
    dedupe_key VARCHAR(200) NOT NULL,
    status VARCHAR(16) NOT NULL,
    create_time DATETIME(6) NOT NULL,
    read_at DATETIME(6),
    expires_at DATETIME(6),
    update_time DATETIME(6)
} ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_notification_dedupe ON aiworker_notification (workspace_id, user_id, dedupe_key);
CREATE INDEX idx_notification_inbox ON aiworker_notification (workspace_id, user_id, status, create_time);
CREATE INDEX idx_notification_expiry ON aiworker_notification (expires_at);

CREATE TABLE aiworker_notification_preference (
    id BIGINT NOT NULL PRIMARY KEY,
    workspace_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    category VARCHAR(64) NOT NULL,
    muted INT NOT NULL,
    digest_mode VARCHAR(16) NOT NULL,
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL
} ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_notification_pref ON aiworker_notification_preference (workspace_id, user_id, category);
