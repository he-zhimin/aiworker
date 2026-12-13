-- V226: per-project git credentials, encrypted at rest.
ALTER TABLE aiworker_code_project
  ADD COLUMN git_username VARCHAR(128) NULL,
  ADD COLUMN git_token_cipher VARCHAR(2048) NULL;
