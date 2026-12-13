-- V224: LoopForge-style branch strategy on code projects.
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS source_branch VARCHAR(256);
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS integrate_branch VARCHAR(256);
ALTER TABLE aiworker_code_project ADD COLUMN IF NOT EXISTS target_branch VARCHAR(256);
