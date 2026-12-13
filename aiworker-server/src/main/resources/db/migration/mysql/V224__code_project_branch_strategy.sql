-- V224: LoopForge-style branch strategy on code projects.
ALTER TABLE aiworker_code_project
  ADD COLUMN source_branch VARCHAR(256) NULL,
  ADD COLUMN integrate_branch VARCHAR(256) NULL,
  ADD COLUMN target_branch VARCHAR(256) NULL;
