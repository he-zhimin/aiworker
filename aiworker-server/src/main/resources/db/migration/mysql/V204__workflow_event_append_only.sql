DELIMITER //
CREATE TRIGGER trg_wf_event_no_update
    BEFORE UPDATE ON aiworker_workflow_run_event
    FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'workflow run events are append-only';
END//
CREATE TRIGGER trg_wf_event_no_delete
    BEFORE DELETE ON aiworker_workflow_run_event
    FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'workflow run events are append-only';
END//
DELIMITER ;
