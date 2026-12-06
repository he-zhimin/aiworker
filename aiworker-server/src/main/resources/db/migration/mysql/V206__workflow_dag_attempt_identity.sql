ALTER TABLE aiworker_workflow_run_step MODIFY COLUMN step_name VARCHAR(255);
ALTER TABLE aiworker_workflow_dag_attempt MODIFY COLUMN dispatch_key VARCHAR(512) NOT NULL;
CREATE UNIQUE INDEX uk_wf_step_attempt
    ON aiworker_workflow_run_step(run_id, step_index, iteration_index, attempt_no, rework_no);
