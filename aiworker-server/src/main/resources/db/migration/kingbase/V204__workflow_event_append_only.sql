CREATE OR REPLACE FUNCTION reject_workflow_event_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'workflow run events are append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_wf_event_no_update
    BEFORE UPDATE ON aiworker_workflow_run_event
    FOR EACH ROW EXECUTE PROCEDURE reject_workflow_event_mutation();
CREATE TRIGGER trg_wf_event_no_delete
    BEFORE DELETE ON aiworker_workflow_run_event
    FOR EACH ROW EXECUTE PROCEDURE reject_workflow_event_mutation();
