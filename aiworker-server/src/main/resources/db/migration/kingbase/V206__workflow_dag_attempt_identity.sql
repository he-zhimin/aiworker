ALTER TABLE aiworker_workflow_run_step ALTER COLUMN step_name TYPE VARCHAR(255);
ALTER TABLE aiworker_workflow_dag_attempt ALTER COLUMN dispatch_key TYPE VARCHAR(512);
CREATE UNIQUE INDEX uk_wf_step_attempt
    ON aiworker_workflow_run_step(run_id, step_index, iteration_index, attempt_no, rework_no);
