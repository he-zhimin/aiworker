-- Phase 10.3: operator-facing install/upgrade/rollback/migration ledger.
CREATE TABLE aiworker_system_lifecycle_event (
    id BIGINT NOT NULL PRIMARY KEY,
    event_type VARCHAR(32) NOT NULL,
    from_version VARCHAR(64),
    to_version VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    note VARCHAR(2000),
    operator VARCHAR(128),
    create_time DATETIME(6) NOT NULL
) ENGINE=InnoDB;
CREATE INDEX idx_system_lifecycle_created ON aiworker_system_lifecycle_event (create_time);
