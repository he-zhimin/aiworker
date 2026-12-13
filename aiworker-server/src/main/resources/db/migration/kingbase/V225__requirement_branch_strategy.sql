-- V225: requirement-level branch overrides (LoopForge-style).
ALTER TABLE aiworker_requirement ADD COLUMN IF NOT EXISTS base_branch VARCHAR(256);
ALTER TABLE aiworker_requirement ADD COLUMN IF NOT EXISTS work_branch VARCHAR(256);
ALTER TABLE aiworker_requirement ADD COLUMN IF NOT EXISTS repository_branches TEXT;
