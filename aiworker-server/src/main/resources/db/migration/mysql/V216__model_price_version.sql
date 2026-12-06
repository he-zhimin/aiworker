-- Phase 8.1: versioned model pricing used for run cost accounting.
CREATE TABLE aiworker_model_price_version (
    id BIGINT NOT NULL PRIMARY KEY,
    provider VARCHAR(100) NOT NULL,
    model VARCHAR(200) NOT NULL,
    currency VARCHAR(16) NOT NULL,
    input_price_per_m DECIMAL(18,6) NOT NULL,
    output_price_per_m DECIMAL(18,6) NOT NULL,
    cache_read_price_per_m DECIMAL(18,6) NOT NULL,
    cache_write_price_per_m DECIMAL(18,6) NOT NULL,
    reasoning_price_per_m DECIMAL(18,6) NOT NULL,
    effective_from DATETIME(6) NOT NULL,
    effective_to DATETIME(6),
    enabled TINYINT(1) NOT NULL,
    note VARCHAR(500),
    created_by BIGINT,
    create_time DATETIME(6) NOT NULL,
    update_time DATETIME(6) NOT NULL,
    deleted INT NOT NULL
) ENGINE=InnoDB;
CREATE UNIQUE INDEX uk_price_version ON aiworker_model_price_version (provider, model, effective_from);
CREATE INDEX idx_price_lookup ON aiworker_model_price_version (provider, model, enabled, effective_from);
