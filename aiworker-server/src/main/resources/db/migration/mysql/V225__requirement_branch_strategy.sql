-- V225: requirement-level branch overrides (LoopForge-style).
ALTER TABLE aiworker_requirement
  ADD COLUMN base_branch VARCHAR(256) NULL,
  ADD COLUMN work_branch VARCHAR(256) NULL,
  ADD COLUMN repository_branches TEXT NULL;
