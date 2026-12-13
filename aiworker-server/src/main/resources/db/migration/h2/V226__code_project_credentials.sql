-- V226: per-project git credentials, encrypted at rest.
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS git_username VARCHAR(128);
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS git_token_cipher VARCHAR(2048);
