-- RFC-083: workspace-isolate cron jobs

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_name = 'aiworker_cron_job' AND column_name = 'workspace_id'
    ) THEN
        ALTER TABLE aiworker_cron_job ADD COLUMN workspace_id BIGINT NOT NULL DEFAULT 1;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_cron_job_workspace ON aiworker_cron_job (workspace_id, deleted);
