CREATE TRIGGER trg_wf_event_no_update
    BEFORE UPDATE ON aiworker_workflow_run_event
    FOR EACH ROW CALL "com.aiworker.workflow.runtime.WorkflowEventAppendOnlyTrigger";
CREATE TRIGGER trg_wf_event_no_delete
    BEFORE DELETE ON aiworker_workflow_run_event
    FOR EACH ROW CALL "com.aiworker.workflow.runtime.WorkflowEventAppendOnlyTrigger";
