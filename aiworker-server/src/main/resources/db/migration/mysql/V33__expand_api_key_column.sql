-- V33: Expand aiworker_model_provider.api_key from VARCHAR(256) to VARCHAR(512)
-- Bailian Token Plan keys exceed 256 chars (observed: 298 chars).
ALTER TABLE aiworker_model_provider MODIFY COLUMN api_key VARCHAR(512) NOT NULL DEFAULT '';
